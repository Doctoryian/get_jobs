'use client'

import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import Link from 'next/link'
import {
  AlertTriangle,
  Ban,
  BarChart3,
  BookmarkPlus,
  ChevronDown,
  ChevronUp,
  Copy,
  Download,
  ExternalLink,
  FileText,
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
import {
  actionLabel, candidateLink, canSelectCandidate, jdLabel, scoreLabel, transferCandidate, unscoredLabels, type CandidateItem,
} from '@/lib/candidate-pool'
import { workspaceJobHash } from '@/lib/job-advice'
import { exportCsvFile } from '@/lib/utils'
import { localDateKey } from '@/lib/workspace'
import { commitWorkspace } from '@/lib/workspace-store'

type PlatformFilter = 'all' | 'boss' | 'liepin' | '51job' | 'zhilian'
type DecisionFilter = 'all' | 'PENDING' | 'DELIVERED' | 'INTERCEPTED' | 'UNSCORED'
type PacePreset = 'recovery' | 'conservative' | 'balanced' | 'fast'

const PAGE_SIZE = 25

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
  minScore: number
  pacePreset: PacePreset
  autoRouteResume: boolean
  crossPlatformDedup: boolean
  todayDeliveredCount: number
  versions: Array<{ id: string; label: string }>
}

interface ScheduleStatus {
  running: boolean
  activeQueueLabel?: string
  dailyLimit: number
  todayDeliveredCount: number
  lastSummary?: string
}

const PLATFORM_META: Record<string, { label: string; cls: string }> = {
  boss: { label: 'BOSS直聘', cls: 'bg-teal-100 text-teal-800 dark:bg-teal-950/60 dark:text-teal-300' },
  liepin: { label: '猎聘', cls: 'bg-orange-100 text-orange-800 dark:bg-orange-950/60 dark:text-orange-300' },
  '51job': { label: '前程无忧', cls: 'bg-indigo-100 text-indigo-800 dark:bg-indigo-950/60 dark:text-indigo-300' },
  zhilian: { label: '智联招聘', cls: 'bg-blue-100 text-blue-800 dark:bg-blue-950/60 dark:text-blue-300' },
}

const DECISION_META: Record<string, { label: string; cls: string }> = {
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

function scoreTone(score: number) {
  if (score >= 82) return 'bg-emerald-600 text-white'
  if (score >= 70) return 'bg-teal-600 text-white'
  if (score >= 55) return 'bg-amber-500 text-white'
  return 'bg-slate-400 text-white dark:bg-slate-700'
}


function splitTags(raw?: string): string[] {
  if (!raw) return []
  return raw
    .split(/[,，]/)
    .map((s) => s.trim())
    .filter(Boolean)
}


function exportStatus(item: CandidateItem) {
  if (item.delivered === 1) return actionLabel(item)
  return unscoredLabels[item.decision] || DECISION_META[item.decision]?.label || item.decision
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
  const [platform, setPlatform] = useState<PlatformFilter>('all')
  const [decision, setDecision] = useState<DecisionFilter>('all')

  useEffect(() => {
    const p = new URLSearchParams(window.location.search).get('platform')
    if (p === 'boss' || p === 'liepin' || p === '51job' || p === 'zhilian') setPlatform(p)
  }, [])
  const [minScoreFilter, setMinScoreFilter] = useState<number>(0)
  const [queryText, setQueryText] = useState('')
  const [onlyDoubleRest, setOnlyDoubleRest] = useState(false)
  const [hideRedFlags, setHideRedFlags] = useState(false)
  const [showFunnelTables, setShowFunnelTables] = useState(true)

  const [candidates, setCandidates] = useState<CandidateItem[]>([])
  const [analytics, setAnalytics] = useState<AnalyticsData | null>(null)
  const [riskStatus, setRiskStatus] = useState<RiskStatus | null>(null)
  const [ackBusy, setAckBusy] = useState(false)
  const [profile, setProfile] = useState<ProfileData>({
    minScore: 70,
    pacePreset: 'balanced',
    autoRouteResume: true,
    crossPlatformDedup: true,
    todayDeliveredCount: 0,
    versions: [],
  })
  const [schedStatus, setSchedStatus] = useState<ScheduleStatus>({
    running: false,
    dailyLimit: 15,
    todayDeliveredCount: 0,
  })

  const [loading, setLoading] = useState(false)
  const [selectedIds, setSelectedIds] = useState<number[]>([])
  const [expandedId, setExpandedId] = useState<number | null>(null)
  const [insightBusyId, setInsightBusyId] = useState<number | null>(null)
  const [greetingDrafts, setGreetingDrafts] = useState<Record<number, string>>({})
  const [savingGreetingId, setSavingGreetingId] = useState<number | null>(null)
  const [queueBusy, setQueueBusy] = useState(false)
  const [delivering, setDelivering] = useState(false)
  const [handoff, setHandoff] = useState<{ candidateId: number; jobId: string } | null>(null)
  const [notice, setNotice] = useState<{ text: string; isError?: boolean } | null>(null)

  const showNotice = useCallback((text: string, isError = false) => {
    setNotice({ text, isError })
  }, [])

  const [page, setPage] = useState(1)
  const [total, setTotal] = useState(0)
  const [loadFailed, setLoadFailed] = useState(false)
  const currentRequest = useRef<AbortController | null>(null)
  const pageCount = Math.max(1, Math.ceil(total / PAGE_SIZE))

  const changePage = (next = 1) => {
    currentRequest.current?.abort()
    setSelectedIds([])
    setExpandedId(null)
    setCandidates([])
    setPage(next)
  }

  const loadAll = useCallback(async () => {
    currentRequest.current?.abort()
    const controller = new AbortController()
    currentRequest.current = controller
    const { signal } = controller
    setLoading(true)
    try {
      const params = new URLSearchParams({ platform, page: String(page), size: String(PAGE_SIZE) })
      if (decision !== 'all') params.set('decision', decision)
      if (minScoreFilter > 0) params.set('minScore', String(minScoreFilter))
      if (queryText.trim()) params.set('q', queryText.trim())
      if (onlyDoubleRest) params.set('onlyDoubleRest', 'true')
      if (hideRedFlags) params.set('hideRedFlags', 'true')

      const read = async (path: string) => {
        const response = await fetch(`${API_BASE}/api/${path}`, { cache: 'no-store', signal })
        return response.ok ? response.json() : null
      }
      const [pool, stats, preferences, schedule, risk] = await Promise.all([
        read(`match/candidates?${params}`), read(`match/analytics?platform=${platform}`),
        read('match/profile'), read('match/schedule'), read('risk/status'),
      ])
      if (signal.aborted) return
      if (!pool?.success || !Array.isArray(pool.items) || !Number.isSafeInteger(pool.total)) {
        throw new Error('候选池响应不完整')
      }
      const items: CandidateItem[] = pool.items
      setLoadFailed(false)
      setCandidates(items)
      setTotal(pool.total)
      setPage(pool.page)
      const eligible = new Set(items.filter(canSelectCandidate).map(item => item.id))
      setSelectedIds(prev => prev.filter(id => eligible.has(id)))
      setAnalytics(stats?.data ?? null)
      if (preferences?.data) {
        const data = preferences.data
        setProfile({
          minScore: data.minScore ?? 70,
          pacePreset: data.pacePreset || 'balanced',
          autoRouteResume: data.autoRouteResume !== false,
          crossPlatformDedup: data.crossPlatformDedup !== false,
          todayDeliveredCount: data.todayDeliveredCount ?? 0,
          versions: data.versions || [],
        })
      }
      if (schedule?.data) setSchedStatus(schedule.data)
      if (risk?.data) setRiskStatus(risk.data)
    } catch {
      if (signal.aborted) return
      setSelectedIds([])
      setCandidates([])
      setTotal(0)
      setLoadFailed(true)
    } finally {
      if (!signal.aborted) setLoading(false)
    }
  }, [platform, decision, minScoreFilter, queryText, onlyDoubleRest, hideRedFlags, page])

  useEffect(() => {
    void loadAll()
    return () => currentRequest.current?.abort()
  }, [loadAll])

  // 队列运行时每 5 秒自动刷新进度与新抓到的候选岗
  useEffect(() => {
    if (!schedStatus.running) return
    const t = setInterval(() => void loadAll(), 5000)
    return () => clearInterval(t)
  }, [schedStatus.running, loadAll])

  const updateSettings = async (patch: Partial<ProfileData>) => {
    try {
      const res = await fetch(`${API_BASE}/api/match/profile`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(patch),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        setProfile({
          minScore: json.data.minScore ?? 70,
          pacePreset: (json.data.pacePreset || 'balanced') as PacePreset,
          autoRouteResume: json.data.autoRouteResume !== false,
          crossPlatformDedup: json.data.crossPlatformDedup !== false,
          todayDeliveredCount: json.data.todayDeliveredCount ?? 0,
          versions: json.data.versions || [],
        })
        showNotice('策略设置已保存并立即对四平台生效。')
      }
    } catch {
      showNotice('保存策略设置失败。', true)
    }
  }

  const handleRunAll = async (mode: 'scan' | 'deliver') => {
    setQueueBusy(true)
    try {
      const res = await fetch(`${API_BASE}/api/match/run-all`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          mode,
          platforms: platform === 'all' ? ['boss', 'liepin', '51job', 'zhilian'] : [platform],
          maxPerKeyword: 20,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        showNotice(json.message)
        void loadAll()
      } else {
        showNotice(json?.message || '启动失败', true)
      }
    } catch {
      showNotice('启动全平台队列失败。', true)
    } finally {
      setQueueBusy(false)
    }
  }

  const handleStopAll = async () => {
    try {
      const res = await fetch(`${API_BASE}/api/match/run-all/stop`, { method: 'POST' })
      if (res.ok) {
        showNotice('已发送紧急停止指令，将在当前一步完成后停止。')
        setTimeout(() => void loadAll(), 1200)
      }
    } catch {
      showNotice('发送停止指令失败。', true)
    }
  }

  const visibleCandidates = candidates
  const deliverableItems = useMemo(() => candidates.filter(canSelectCandidate), [candidates])

  const handleAckAlert = async () => {
    setAckBusy(true)
    try {
      const res = await fetch(`${API_BASE}/api/risk/ack-alert`, { method: 'POST' })
      const json = await res.json()
      if (res.ok && json?.success) {
        if (json.data) setRiskStatus(json.data)
        showNotice('已解除人工接管告警，可恢复抓岗与投递任务。')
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
      exportStatus(c),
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
          scoreLabel(c), PLATFORM_META[c.platform]?.label || c.platform, exportStatus(c),
          c.companyName, c.jobName, c.salary, tagText, c.matchedEvidence,
        ].map(markdownCell)
        return `| ${cells.join(' | ')} | ${link} |`
      }),
    ]
    downloadBlob(`GetJob-候选岗位-${stamp}.md`, lines.join('\n'), 'text/markdown;charset=utf-8')
    showNotice(`已导出 ${visibleCandidates.length} 条候选岗位至 Markdown 复盘表。`)
  }

  const selectAllPendingMatched = () => {
    setSelectedIds(
      deliverableItems.filter((c) => c.decision === 'MATCH' && c.score >= profile.minScore).map((c) => c.id)
    )
  }

  const handleBatchDeliver = async () => {
    if (selectedIds.length === 0) return
    setDelivering(true)
    try {
      const res = await fetch(`${API_BASE}/api/match/deliver-selected`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ candidateIds: selectedIds }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        showNotice(json.message || `已启动跨平台定向投递（${selectedIds.length} 个岗位）。`)
        setSelectedIds([])
        void loadAll()
      } else {
        showNotice(json?.message || '启动定向投递失败', true)
      }
    } catch {
      showNotice('定向投递请求失败。', true)
    } finally {
      setDelivering(false)
    }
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
        setSelectedIds((prev) => prev.filter((id) => candidates.find((c) => c.id === id)?.companyName !== companyName))
        void loadAll()
      } else {
        showNotice(json?.message || '拉黑失败', true)
      }
    } catch {
      showNotice('拉黑请求失败。', true)
    }
  }

  // 仅缓存用户尚未保存的内容。自动刷新时不让旧草稿遮住后端的最新结果。
  const forgetDraft = (id: number) => setGreetingDrafts(prev => {
    const next = { ...prev }
    delete next[id]
    return next
  })

  const handleGenerateInsights = async (item: CandidateItem) => {
    setExpandedId(item.id)
    if (greetingDrafts[item.id] !== undefined && !window.confirm('重新生成会替换这条岗位尚未保存的开场白，是否继续？')) return
    setInsightBusyId(item.id)
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates/${item.id}/insights`, { method: 'POST' })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        const updated: CandidateItem = json.data
        setCandidates((prev) => prev.map((c) => (c.id === updated.id ? updated : c)))
        forgetDraft(updated.id)
        showNotice(`已为「${item.jobName}」生成定制开场白、差距诊断与面试追问。`)
      } else {
        showNotice(json?.message || '生成 AI 深度诊断失败', true)
      }
    } catch {
      showNotice('调用 AI 诊断失败，请检查当前 AI 服务配置和连接。', true)
    } finally {
      setInsightBusyId(null)
    }
  }

  const handleSaveGreeting = async (id: number, text: string) => {
    setSavingGreetingId(id)
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates/${id}/greeting`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ greetingDraft: text }),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        setCandidates((prev) => prev.map((c) => (c.id === id ? json.data : c)))
        forgetDraft(id)
        showNotice('开场白已保存。已有操作记录中的草稿不会被改写。')
      } else {
        showNotice(json?.message || '保存开场白失败，已保留本次编辑。', true)
      }
    } catch {
      showNotice('保存开场白失败。', true)
    } finally {
      setSavingGreetingId(null)
    }
  }

  const handleCopyText = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text)
      showNotice('已复制到剪贴板。')
    } catch {
      showNotice('复制失败，请手动选中复制。', true)
    }
  }

  const handleClearPool = async () => {
    const scope = platform === 'all' ? '全部平台' : PLATFORM_META[platform].label
    if (!window.confirm(`清空${scope}的全部候选及操作快照？此操作不限于本页或筛选结果，不能撤销。已转入求职进度的记录不受影响。`)) return
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates?platform=${platform}`, { method: 'DELETE' })
      if (res.ok) {
        setSelectedIds([])
        showNotice(`已清空${platform === 'all' ? '全部平台' : PLATFORM_META[platform]?.label}候选记录。`)
        void loadAll()
      }
    } catch {
      showNotice('清空候选记录失败。', true)
    }
  }

  const totals = analytics?.totals

  return (
    <div className="mx-auto max-w-6xl space-y-5 p-4 md:p-6">
      {/* 顶部标题与一键全平台队列操作 */}
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h1 className="flex items-center gap-2 text-2xl font-bold tracking-tight">
            <Layers className="h-6 w-6 text-primary" />
            跨平台候选总池与漏斗分析
          </h1>
          <p className="mt-1 text-sm text-muted-foreground">
            统一汇总 BOSS / 猎聘 / 51job / 智联抓岗打分结果，自动跨平台去重、一键拉黑、AI 定制开场白与批量勾选投递。
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Button
            type="button"
            variant="outline"
            disabled={queueBusy || schedStatus.running}
            onClick={() => void handleRunAll('scan')}
          >
            <Sparkles className="mr-1.5 h-4 w-4 text-orange-500" />
            {platform === 'all' ? '全平台一键抓岗' : `抓取 ${PLATFORM_META[platform]?.label}`}
          </Button>
          <Button
            type="button"
            disabled={queueBusy || schedStatus.running}
            onClick={() => void handleRunAll('deliver')}
          >
            <Play className="mr-1.5 h-4 w-4" />
            按额度定量巡航
          </Button>
          {schedStatus.running && (
            <Button type="button" variant="destructive" onClick={() => void handleStopAll()}>
              <Square className="mr-1.5 h-3.5 w-3.5" />
              全部停止
            </Button>
          )}
          <Button type="button" variant="ghost" size="icon" onClick={() => void loadAll()} title="刷新">
            <RefreshCw className={`h-4 w-4 ${loading ? 'animate-spin' : ''}`} />
          </Button>
        </div>
      </div>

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
            <span>{riskStatus.healthSummary}</span>
            <span className="rounded-full border bg-background/80 px-2 py-0.5 text-[11px] font-medium text-foreground">
              本小时投递 {riskStatus.hourlyCount}/{riskStatus.hourlyLimit}
            </span>
            <span className="rounded-full border bg-background/80 px-2 py-0.5 text-[11px] font-medium text-foreground">
              详情点击 {riskStatus.hourlyCardClicks ?? 0}/{riskStatus.hourlyCardClickLimit ?? 45}
            </span>
            <span className="rounded-full border bg-background/80 px-2 py-0.5 text-[11px] font-medium text-foreground">
              安全时段 {riskStatus.activeHoursEnabled ? `${riskStatus.activeStart}–${riskStatus.activeEnd}` : '未限'}
            </span>
            <span className="rounded-full border bg-background/80 px-2 py-0.5 text-[11px] font-medium text-foreground">
              AI异常：{riskStatus.aiFailClosed ? '保守跳过' : '转人工核实'}
            </span>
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
        </div>
      )}

      {/* 队列运行中实时横幅 */}
      {schedStatus.running && (
        <div className="flex items-center justify-between gap-3 rounded-xl border border-amber-300 bg-amber-50 px-4 py-3 text-sm text-amber-900 dark:border-amber-800 dark:bg-amber-950/40 dark:text-amber-200">
          <div className="flex items-center gap-2 font-medium">
            <Loader2 className="h-4 w-4 animate-spin" />
            <span>队列执行中：{schedStatus.activeQueueLabel || '正在串行处理已登录平台…'}（每 5 秒自动刷新列表）</span>
          </div>
          <Button type="button" size="sm" variant="destructive" onClick={() => void handleStopAll()}>
            停止
          </Button>
        </div>
      )}

      {notice && (
        <div
          className={`rounded-lg border px-4 py-2.5 text-xs font-medium ${
            notice.isError
              ? 'border-rose-300 bg-rose-50 text-rose-800 dark:border-rose-900 dark:bg-rose-950/40 dark:text-rose-200'
              : 'border-teal-300 bg-teal-50 text-teal-900 dark:border-teal-900 dark:bg-teal-950/40 dark:text-teal-200'
          }`}
        >
          {notice.text}
        </div>
      )}

      {/* 全局策略控制条：AI 门槛 + 风控节奏 + 多简历路由 + 跨平台去重 */}
      <Card>
        <CardContent className="grid gap-4 pt-5 md:grid-cols-4">
          <div>
            <div className="text-xs text-muted-foreground">AI 最低匹配门槛</div>
            <div className="mt-1.5 flex items-center gap-2">
              <Button
                type="button"
                size="sm"
                variant="outline"
                onClick={() => void updateSettings({ minScore: Math.max(40, profile.minScore - 5) })}
              >
                -5
              </Button>
              <span className="min-w-[60px] text-center text-base font-bold text-primary">{profile.minScore} 分</span>
              <Button
                type="button"
                size="sm"
                variant="outline"
                onClick={() => void updateSettings({ minScore: Math.min(95, profile.minScore + 5) })}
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
              {schedStatus.todayDeliveredCount} <span className="text-xs font-normal text-muted-foreground">/ {schedStatus.dailyLimit} 条</span>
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
            <Button type="button" variant="ghost" size="sm" onClick={() => setShowFunnelTables((v) => !v)}>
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
                        暂无数据，点击右上角「全平台一键抓岗」即可生成关键词命中排行。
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

      {/* 筛选 + 批量定向投递栏 */}
      <Card>
        <CardContent className="space-y-3 pt-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex flex-wrap items-center gap-1.5 text-xs">
              {(['all', 'boss', 'liepin', '51job', 'zhilian'] as PlatformFilter[]).map((pk) => (
                <button
                  key={pk}
                  type="button"
                  onClick={() => { if (pk !== platform) { changePage(); setPlatform(pk) } }}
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
              ] as Array<{ key: DecisionFilter; label: string }>).map((d) => (
                <button
                  key={d.key}
                  type="button"
                  onClick={() => { if (d.key !== decision) { changePage(); setDecision(d.key); if (d.key === 'UNSCORED') setMinScoreFilter(0) } }}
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
                disabled={decision === 'UNSCORED'}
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
            </div>
          </div>

          <div className="flex flex-wrap items-center justify-between gap-2 border-t pt-3">
            <div className="text-xs text-muted-foreground">
              共 <strong>{total}</strong> 条 · 本页 {visibleCandidates.length} 条 · 可选 {deliverableItems.length} 条 · 已选 {selectedIds.length} 条
            </div>
            <div className="flex items-center gap-2 text-xs">
              <Button type="button" size="sm" variant="outline" disabled={page <= 1 || loading} onClick={() => changePage(page - 1)}>上一页</Button>
              <span aria-live="polite">第 {page} / {pageCount} 页</span>
              <Button type="button" size="sm" variant="outline" disabled={page >= pageCount || loading} onClick={() => changePage(page + 1)}>下一页</Button>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <Button type="button" size="sm" variant="outline" onClick={selectAllPendingMatched}>
                全选本页达标待投 (≥{profile.minScore}分)
              </Button>
              {selectedIds.length > 0 && (
                <Button type="button" size="sm" variant="ghost" onClick={() => setSelectedIds([])}>
                  取消勾选
                </Button>
              )}
              <Button
                type="button"
                size="sm"
                disabled={selectedIds.length === 0 || delivering || schedStatus.running}
                onClick={() => void handleBatchDeliver()}
              >
                <Send className="mr-1.5 h-3.5 w-3.5" />
                跨平台批量定向投递 ({selectedIds.length})
              </Button>
              <Button type="button" size="sm" variant="outline" onClick={handleExportCsv}>
                <Download className="mr-1 h-3.5 w-3.5" />
                导出本页 CSV
              </Button>
              <Button type="button" size="sm" variant="outline" onClick={handleExportMarkdown}>
                <FileText className="mr-1 h-3.5 w-3.5" />
                导出本页 MD
              </Button>
              <Button type="button" size="sm" variant="ghost" onClick={() => void handleClearPool()}>
                <Trash2 className="mr-1 h-3.5 w-3.5" />
                清空当前池
              </Button>
            </div>
          </div>
        </CardContent>
      </Card>

      {/* 候选岗位列表 */}
      {loadFailed ? (
        <div role="alert" className="rounded-lg border p-5 text-sm">
          暂时无法读取候选岗位，请确认本地服务和访问授权。
          <Button type="button" variant="outline" size="sm" onClick={() => void loadAll()}>重新加载</Button>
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
          {visibleCandidates.map((item) => {
            const pMeta = PLATFORM_META[item.platform] || { label: item.platform, cls: 'bg-muted text-foreground' }
            const dMeta = DECISION_META[item.decision] || { label: unscoredLabels[item.decision] || item.decision, cls: 'bg-muted text-muted-foreground' }
            const canSelect = canSelectCandidate(item)
            const checked = selectedIds.includes(item.id)
            const expanded = expandedId === item.id
            const draftVal = greetingDrafts[item.id] ?? item.greetingDraft ?? ''
            const bTags = splitTags(item.benefitTags)
            const rTags = splitTags(item.redFlagTags)

            return (
              <Card key={item.id} className={checked ? 'border-primary ring-1 ring-primary/30' : ''}>
                <CardContent className="p-4 text-xs">
                  <div className="flex flex-wrap items-start justify-between gap-3">
                    <div className="flex min-w-0 items-start gap-3">
                      {canSelect && (
                        <input
                          type="checkbox"
                          checked={checked}
                          onChange={() =>
                            setSelectedIds((prev) =>
                              prev.includes(item.id) ? prev.filter((x) => x !== item.id) : [...prev, item.id]
                            )
                          }
                          className="mt-1 h-4 w-4 cursor-pointer accent-primary"
                        />
                      )}
                      <div className="min-w-0 space-y-1.5 [overflow-wrap:anywhere]">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className={`rounded px-1.5 py-0.5 text-[11px] font-bold ${scoreTone(item.score)}`}>
                            {scoreLabel(item)}
                          </span>
                          <span className={`rounded px-1.5 py-0.5 text-[11px] font-medium ${pMeta.cls}`}>
                            {pMeta.label}
                          </span>
                          <span className={`rounded px-1.5 py-0.5 text-[11px] ${dMeta.cls}`}>
                            {dMeta.label}
                          </span>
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
                          <span className="text-sm font-semibold text-foreground">{item.jobName}</span>
                          {item.salary && <span className="text-sm font-semibold text-primary">{item.salary}</span>}
                          <span className="text-muted-foreground">
                            {item.companyName}
                            {item.location ? ` · ${item.location}` : ''}
                            {item.keyword ? ` · 搜索词：${item.keyword}` : ''}
                          </span>
                        </div>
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
                      <Button
                        type="button"
                        size="sm"
                        variant="outline"
                        onClick={() => handleAddToPipeline(item)}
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
                        onClick={() => {
                          if (item.missingSkills || item.interviewTips) {
                            setExpandedId(expanded ? null : item.id)
                          } else {
                            void handleGenerateInsights(item)
                          }
                        }}
                      >
                        {insightBusyId === item.id ? (
                          <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" />
                        ) : (
                          <Sparkles className="mr-1 h-3.5 w-3.5 text-primary" />
                        )}
                        {item.missingSkills || item.interviewTips ? (expanded ? '收起诊断' : 'AI 诊断与话术') : '生成 AI 诊断'}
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

                  {/* 展开的 AI 深度诊断与可编辑定制开场白 */}
                  {expanded && (
                    <div className="mt-3 space-y-3 rounded-lg border bg-muted/30 p-3.5">
                      <div className="flex items-center justify-between">
                        <span className="font-semibold text-foreground">AI 定制开场白{item.platform === 'boss' && '（BOSS 定向投递将优先使用）'}</span>
                        <Button
                          type="button"
                          size="sm"
                          variant="ghost"
                          disabled={insightBusyId !== null || savingGreetingId !== null}
                          onClick={() => void handleGenerateInsights(item)}
                        >
                          <RefreshCw className={`mr-1 h-3 w-3 ${insightBusyId === item.id ? 'animate-spin' : ''}`} />
                          重新生成
                        </Button>
                      </div>
                      <textarea
                        rows={3}
                        aria-label="编辑开场白"
                        disabled={insightBusyId === item.id || savingGreetingId === item.id}
                        value={draftVal}
                        onChange={(e) => setGreetingDrafts((prev) => ({ ...prev, [item.id]: e.target.value }))}
                        placeholder="点击「生成 AI 诊断」自动生成，或直接手动编写…"
                        className="w-full rounded-md border bg-background p-2.5 text-xs leading-relaxed focus:outline-none focus:ring-2 focus:ring-primary/40"
                      />
                      <div className="flex flex-wrap gap-2">
                        <Button
                          type="button"
                          size="sm"
                          disabled={savingGreetingId !== null || insightBusyId !== null}
                          onClick={() => void handleSaveGreeting(item.id, draftVal)}
                        >
                          <Save className="mr-1 h-3.5 w-3.5" />
                          {savingGreetingId === item.id ? '保存中…' : '保存话术'}
                        </Button>
                        <Button type="button" size="sm" variant="outline" onClick={() => void handleCopyText(draftVal)}>
                          <Copy className="mr-1 h-3.5 w-3.5" />
                          复制话术
                        </Button>
                      </div>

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
          })}
        </div>
      )}
    </div>
  )
}
