'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import Link from 'next/link'
import {
  Ban,
  ChevronDown,
  ChevronUp,
  Clock,
  ExternalLink,
  FileText,
  Filter,
  Layers,
  RefreshCw,
  Send,
  Settings2,
  ShieldCheck,
  Sparkles,
  Trash2,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent } from '@/components/ui/card'
import { API_BASE } from '@/lib/api'
import { BossCapacity, BossLastRun, BossSignals, bossBlock, type BossQuota, type BossReport } from './BossStatus'
import DeliveryReviewDialog from './DeliveryReviewDialog'
import {
  actionLabel, candidateLink, canReviewCandidate, currentMinimum, deliveryRequest, isClosedCandidate, jdLabel,
  matchIssue, sameSelection, scoreLabel, unscoredLabels, type CandidateItem,
} from '@/lib/candidate-pool'

type PlatformKey = 'boss' | 'liepin' | '51job' | 'zhilian'

interface ResumeVersionItem {
  id: string
  label: string
}

interface MatchProfile {
  boundVersionId: string
  minScore: number
  pacePreset?: string
  paceLabel?: string
  maxCardClicksPerHour?: number
  previewReserve?: number
  maxSessionMinutes?: number
  suppressFirstImgResume?: boolean
  versions: ResumeVersionItem[]
}


interface ScheduleState {
  enabled: boolean
  timesText: string
  dailyLimit: number
  todayDeliveredCount: number
}

interface ResumeMatchPanelProps {
  platform: PlatformKey
  isLoggedIn?: boolean
  isDelivering?: boolean
  onConfigUpdated?: () => void
  onDeliveryStateChange?: () => void
  boss?: {
    quota: BossQuota | null; lastRun?: BossReport; dirty: boolean; debugging: boolean
    start: () => void; stop: () => void; refresh: () => void
  }
}

const PLATFORM_LABELS: Record<PlatformKey, string> = {
  boss: 'BOSS直聘',
  liepin: '猎聘',
  '51job': '51job',
  zhilian: '智联招聘',
}

const DECISION_LABELS: Record<string, { text: string; cls: string }> = {
  SKIP_CLOSED: { text: '岗位已关闭', cls: 'bg-muted text-muted-foreground' },
  MATCH: { text: 'AI达标', cls: 'bg-emerald-100 text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300' },
  SKIP_AI: { text: 'AI不符', cls: 'bg-amber-100 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300' },
  SKIP_AI_REJECT: { text: 'AI 判定不符，未给分', cls: 'bg-amber-100 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300' },
  SKIP_OUTSOURCING: { text: '外包/派遣拦截', cls: 'bg-rose-100 text-rose-800 dark:bg-rose-950/60 dark:text-rose-300' },
  SKIP_BLACKLIST: { text: '黑名单拦截', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
  SKIP_DUPLICATE: { text: '跨平台去重', cls: 'bg-sky-100 text-sky-800 dark:bg-sky-950/60 dark:text-sky-300' },
  SKIP_SALARY: { text: '薪资不符', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
  SKIP_DEAD_HR: { text: 'HR不活跃', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
}

/**
 * 平台页精简顶栏（v2.5.0 去重版）：
 * - 全局简历绑定 / AI 门槛 / 护号节奏 / 每日定时统一收口至「全局策略与护号中心（/#channels）」，避免四平台重复表单造成困惑；
 * - 本组件只保留 1 行只读全局策略摘要 + 属于当前平台的「抓岗打分 / 查看本平台候选 / 可折叠快速预览」动作。
 */
export default function ResumeMatchPanel({
  platform,
  isLoggedIn = false,
  isDelivering = false,
  boss,
  onDeliveryStateChange,
}: ResumeMatchPanelProps) {
  const [profile, setProfile] = useState<MatchProfile>({
    boundVersionId: '',
    minScore: 70,
    pacePreset: 'balanced',
    paceLabel: '标准均衡',
    versions: [],
  })
  const [schedule, setSchedule] = useState<ScheduleState>({
    enabled: false,
    timesText: '09:30',
    dailyLimit: 15,
    todayDeliveredCount: 0,
  })
  const [candidates, setCandidates] = useState<CandidateItem[]>([])
  const [total, setTotal] = useState(0)
  const request = useRef<AbortController | null>(null)
  const [loadingCandidates, setLoadingCandidates] = useState(false)
  const [candidateFilter, setCandidateFilter] = useState<'all' | 'matched' | 'undelivered'>('matched')
  const [showPreview, setShowPreview] = useState(false)
  const [minimum, setMinimum] = useState<number | null>(null)
  const [selected, setSelected] = useState(new Map<number, CandidateItem>())
  const [reviewing, setReviewing] = useState<CandidateItem[] | null>(null)
  const [scanning, setScanning] = useState(false)
  const [deliveringSelected, setDeliveringSelected] = useState(false)
  const [notice, setNotice] = useState<{ text: string; error?: boolean; startedAfter?: number } | null>(null)
  const finishedAt = boss?.lastRun?.finishedAt ?? 0

  const loadGlobalSummary = useCallback(async () => {
    try {
      const [profRes, schedRes] = await Promise.all([
        fetch(`${API_BASE}/api/match/profile`, { cache: 'no-store' }),
        fetch(`${API_BASE}/api/match/schedule`, { cache: 'no-store' }),
      ])
      if (profRes.ok) {
        const pj = await profRes.json()
        if (pj?.success && pj.data) {
          setProfile({ ...pj.data, versions: Array.isArray(pj.data.versions) ? pj.data.versions : [] })
        }
      }
      if (schedRes.ok) {
        const sj = await schedRes.json()
        if (sj?.success && sj.data) {
          setSchedule(sj.data)
        }
      }
    } catch {
      setNotice({ text: '未能读取全局策略摘要，请刷新核实。', error: true })
    }
  }, [])

  const loadCandidates = useCallback(async () => {
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    const { signal } = controller
    setLoadingCandidates(true)
    try {
      const params = new URLSearchParams({ platform, size: '25', review: 'true' })
      if (candidateFilter === 'matched') {
        params.set('decision', 'PENDING')
      } else if (candidateFilter === 'undelivered') {
        params.set('onlyUndelivered', 'true')
      }
      const res = await fetch(`${API_BASE}/api/match/candidates?${params}`, { cache: 'no-store', signal })
      if (!res.ok) throw new Error('读取候选列表失败')
      const json = await res.json()
      if (signal.aborted) return
      if (!json?.success || !Array.isArray(json.items)) throw new Error('候选数据格式错误')
      const items: CandidateItem[] = json.items
      setCandidates(items)
      setTotal(json.total)
      setNotice(prev => prev?.startedAfter != null && prev.startedAfter !== finishedAt ? null : prev)
      setMinimum(currentMinimum(json.minScore))
    } catch {
      if (signal.aborted) return
      setCandidates([])
      setMinimum(null)
      setSelected(new Map())
      setTotal(0)
      setNotice({ text: '读取候选预览失败，请刷新后重试。', error: true })
    } finally {
      if (!signal.aborted) setLoadingCandidates(false)
    }
  }, [platform, candidateFilter, finishedAt])

  useEffect(() => {
    void loadGlobalSummary()
  }, [loadGlobalSummary])

  useEffect(() => {
    void loadCandidates()
    const refresh = () => void loadCandidates()
    window.addEventListener('focus', refresh)
    return () => {
      request.current?.abort()
      window.removeEventListener('focus', refresh)
    }
  }, [loadCandidates])

  useEffect(() => {
    if (!isDelivering && !scanning) return
    const timer = window.setInterval(() => {
      void loadCandidates()
      void loadGlobalSummary()
    }, 5000)
    return () => window.clearInterval(timer)
  }, [isDelivering, scanning, loadCandidates, loadGlobalSummary])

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
        setShowPreview(true)
        setNotice({
          startedAfter: finishedAt,
          text: json.message || `已开始 ${PLATFORM_LABELS[platform]} 抓岗与 AI 打分（仅预览不投递），下方列表每 5 秒自动刷新。`,
        })
        onDeliveryStateChange?.()
      } else {
        setNotice({ text: json?.message || '无法启动抓岗打分', error: true })
      }
    } catch {
      setNotice({ text: '启动抓岗打分失败，请检查本地服务。', error: true })
    } finally {
      setScanning(false)
    }
  }

  const handleDeliverSelected = async () => {
    if (!canConfirm || !reviewing) return
    setReviewing(null)
    setDeliveringSelected(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/${platform}/deliver-selected`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(deliveryRequest(reviewing)),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        setNotice({ text: json.message || `已受理 ${reviewing.length} 个岗位，请在原平台核实结果。`, startedAfter: finishedAt })
        setSelected(new Map())
        onDeliveryStateChange?.()
      } else {
        setNotice({ text: json?.message || '精准投递启动失败', error: true })
        if (res.status === 409) { setSelected(new Map()); void loadCandidates() }
      }
    } catch {
      setNotice({ text: '精准投递启动失败，请检查服务。', error: true })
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
        setNotice({
          text: `已将「${companyName}」加入四平台共享黑名单（同步拦截 ${json.data?.updatedCandidates ?? 0} 条待投记录）。`,
        })
        void loadCandidates()
      } else {
        setNotice({ text: json?.message || '拉黑失败', error: true })
      }
    } catch {
      setNotice({ text: '拉黑请求失败，请检查服务。', error: true })
    }
  }

  const handleClearCandidates = async () => {
    if (!window.confirm(`清空 ${PLATFORM_LABELS[platform]} 的全部候选及操作快照？此操作不限于预览列表，不能撤销。`)) return
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates?platform=${platform}`, { method: 'DELETE' })
      if (res.ok) {
        request.current?.abort()
        setLoadingCandidates(false)
        setCandidates([])
        setTotal(0)
        setSelected(new Map())
        setNotice({ text: `已清空 ${PLATFORM_LABELS[platform]} 候选预览记录。` })
      }
    } catch {
      setNotice({ text: '清空候选记录失败', error: true })
    }
  }

  const selectableCandidates = candidates.filter(item => item.platform === platform && canReviewCandidate(item, minimum))
  const selection = selectableCandidates.filter(item => selected.has(item.id))
  const stale = selection.length !== selected.size || selection.some(item => !sameSelection(item, selected.get(item.id)))

  const toggleSelect = (item: CandidateItem) => {
    setSelected(prev => {
      const next = new Map(prev)
      if (next.has(item.id)) next.delete(item.id)
      else next.set(item.id, item)
      return next
    })
  }

  const selectAllMatched = () => {
    if (stale) return
    setSelected(new Map(selectableCandidates.map(c => [c.id, c])))
  }

  const activeResumeLabel =
    profile.versions.find((v) => v.id === profile.boundVersionId)?.label ||
    (profile.versions.length > 0 ? profile.versions[0].label : 'AI 简历简介')

  const isRecovery = profile.pacePreset === 'recovery'
  const busy = !isLoggedIn || isDelivering || scanning || deliveringSelected || !!boss?.dirty
  const paused = !!boss?.debugging || !!bossBlock(boss?.quota)
  const canDeliver = !busy && !paused && !loadingCandidates && !stale && selected.size > 0
  const canConfirm = canDeliver && reviewing?.length === selection.length &&
    reviewing.every(item => sameSelection(item, selected.get(item.id)))

  return (
    <Card className="border-primary/20 bg-card/95 shadow-sm">
      {reviewing && <DeliveryReviewDialog items={reviewing} disabled={!canConfirm}
        onCancel={() => setReviewing(null)} onConfirm={() => void handleDeliverSelected()} />}
      <CardContent className="space-y-3 pt-4 pb-4">
        {boss && <>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-base font-semibold">本次运行</h2>
            <div className="flex items-center gap-2 text-xs">
              <span className={isLoggedIn ? 'text-primary' : 'text-amber-800 dark:text-amber-300'}>
                {isDelivering ? '任务运行中' : isLoggedIn ? 'BOSS 已登录' : '等待登录'}
              </span>
              <Button size="sm" variant="ghost" type="button" onClick={boss.refresh}><RefreshCw aria-hidden className="mr-1 size-3.5" />刷新余量</Button>
            </div>
          </div>
          <BossCapacity quota={boss.quota} reserve={profile.previewReserve} />
          <Link className="text-xs text-primary hover:underline" href="/candidates?platform=boss#reserve" prefetch={false}>调整预览预留次数</Link>
          <div className="grid gap-2 text-xs leading-5 sm:grid-cols-3">
            {[
              ['抓岗预览', `每个关键词最多查看 ${Math.min(20, boss.quota?.maxCardsPerKeyword ?? 20)} 条详情，打分但不发消息。`],
              ['自动投递', '按已保存的条件筛选并发起沟通，不会重投预览列表。'],
              ['勾选投递', '只处理下方勾选的岗位，逐一核实后联系。'],
            ].map(([name, text]) => <div key={name} className="rounded-lg bg-muted/60 px-3 py-2">
              <strong className="text-foreground">{name}</strong><p className="text-muted-foreground">{text}</p>
            </div>)}
          </div>
          {boss.dirty && <p role="status" className="text-xs font-medium text-amber-800 dark:text-amber-300">配置尚未保存。先保存，再按新条件启动。</p>}
          {boss.debugging && <p className="text-xs text-amber-800 dark:text-amber-300">调试模式只允许预览。要发起沟通，请在「投递行为」中关闭并保存。</p>}
        </>}
        {/* 第 1 行：四平台共享全局策略摘要（只读展示，唯一编辑入口收口到 /#channels） */}
        <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg border bg-muted/35 px-3 py-2 text-xs">
          <div className="flex flex-wrap items-center gap-2">
            <span className="inline-flex items-center gap-1 font-semibold text-foreground">
              <Sparkles className="h-3.5 w-3.5 text-primary" />
              四平台共享全局策略
            </span>
            <span className="inline-flex items-center gap-1 rounded-full border bg-background px-2 py-0.5 text-[11px]">
              <FileText className="h-3 w-3 text-primary" />
              简历：{activeResumeLabel}
            </span>
            <span className="rounded-full border bg-background px-2 py-0.5 text-[11px] font-medium text-primary">
              AI 门槛 ≥ {minimum ?? '—'} 分
            </span>
            <span
              className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-medium ${
                isRecovery
                  ? 'border-amber-300 bg-amber-50 text-amber-800 dark:border-amber-800 dark:bg-amber-950/50 dark:text-amber-200'
                  : 'bg-background text-foreground'
              }`}
            >
              <ShieldCheck className="h-3 w-3" />
              护号：{profile.paceLabel || '标准均衡'}
              {profile.maxCardClicksPerHour ? `（详情≤${profile.maxCardClicksPerHour}/时）` : ''}
            </span>
            <span className="inline-flex items-center gap-1 rounded-full border bg-background px-2 py-0.5 text-[11px] text-muted-foreground">
              <Clock className="h-3 w-3" />
              定时：{schedule.enabled ? `${schedule.timesText} · 今日 ${schedule.todayDeliveredCount}/${schedule.dailyLimit}` : '未开启'}
            </span>
          </div>
          <Link
            href="/#channels"
            prefetch={false}
            className="inline-flex items-center gap-1 rounded-md border border-primary/30 bg-background px-2.5 py-1 text-[11px] font-medium text-primary hover:bg-primary/5"
          >
            <Settings2 className="h-3 w-3" />
            修改全局策略与护号 ↗
          </Link>
        </div>

        {isRecovery && (
          <div className="rounded-lg border border-amber-200 bg-amber-50/70 px-3 py-2 text-xs text-amber-900 dark:border-amber-900/60 dark:bg-amber-950/35 dark:text-amber-200">
            当前处于<strong>「养号恢复期」</strong>：单轮最多浏览 25 张详情卡片、最长 12 分钟自动收尾、每日建议 ≤ 6 投，并自动暂停首句发图片简历。
          </div>
        )}

        {/* 第 2 行：本平台专属快捷动作 */}
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2">
            <Button
              type="button"
              size="sm"
              disabled={busy || !!bossBlock(boss?.quota, true, profile.previewReserve)}
              variant={boss ? 'outline' : 'default'}
              onClick={handleStartPlatformScan}
            >
              <Filter className="mr-1.5 h-3.5 w-3.5" />
              {scanning ? '正在启动抓岗打分…' : boss ? '抓岗预览（不投递）' : `先抓 ${PLATFORM_LABELS[platform]} JD 并 AI 打分（不投递）`}
            </Button>
            {boss && (isDelivering
              ? <Button type="button" size="sm" variant="destructive" onClick={boss.stop}>停止投递</Button>
              : <Button type="button" size="sm" onClick={boss.start} disabled={busy || paused}>
                  <Send className="mr-1.5 size-3.5" aria-hidden />开始自动投递
                </Button>)}
            <Link
              href={`/candidates?platform=${platform}`}
              prefetch={false}
              className="inline-flex h-8 items-center gap-1.5 rounded-md border px-2.5 text-xs font-medium text-primary hover:bg-primary/5"
            >
              <Layers className="h-3.5 w-3.5" />
              在候选总池查看本平台 ↗
            </Link>
          </div>

          <Button
            type="button"
            size="sm"
            variant="ghost"
            onClick={() => {
              const next = !showPreview
              setShowPreview(next)
              if (next) void loadCandidates()
            }}
          >
            {showPreview ? '收起本平台候选预览' : boss ? `勾选投递 · 查看候选 (${candidates.length}/${total})` : `快速预览本平台候选 (${candidates.length}/${total})`}
            {showPreview ? <ChevronUp className="ml-1 h-3.5 w-3.5" /> : <ChevronDown className="ml-1 h-3.5 w-3.5" />}
          </Button>
        </div>

        {boss && <BossLastRun report={boss.lastRun} />}
        {notice && (
          <div
            role={notice.error ? 'alert' : 'status'}
            className={`rounded-md border px-3 py-2 text-xs ${
              notice.error
                ? 'border-destructive/20 bg-destructive/10 text-destructive'
                : 'border-emerald-500/20 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
            }`}
          >
            {notice.text}
          </div>
        )}

        {/* 可折叠本平台候选列表（默认收起，保持平台配置页干净） */}
        {showPreview && (
          <div className="space-y-3 border-t pt-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-1.5 text-xs">
                {(['matched', 'undelivered', 'all'] as const).map((f) => (
                  <button
                    key={f}
                    type="button"
                    onClick={() => { if (f !== candidateFilter) { setSelected(new Map()); setCandidates([]); setCandidateFilter(f) } }}
                    className={`rounded-md border px-2.5 py-1 transition ${
                      candidateFilter === f
                        ? 'border-primary bg-primary/10 font-medium text-primary'
                        : 'border-border text-muted-foreground hover:text-foreground'
                    }`}
                  >
                    {f === 'matched' ? `仅达标 (≥${minimum ?? '—'}分)` : f === 'undelivered' ? '仅未投递' : '全部记录'}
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
                <Button type="button" size="sm" variant="outline" onClick={selectAllMatched}
                  disabled={loadingCandidates || deliveringSelected || stale || !selectableCandidates.length}>
                  全选达标未投
                </Button>
                {selected.size > 0 && <Button type="button" size="sm" variant="ghost" disabled={deliveringSelected}
                  onClick={() => setSelected(new Map())}>取消勾选</Button>}
                <Button
                  type="button"
                  size="sm"
                  disabled={!canDeliver}
                  onClick={() => setReviewing(selection)}
                >
                  <Send className="mr-1 h-3.5 w-3.5" />
                  精准投递已选 ({selected.size})
                </Button>
              </div>
            </div>

            {!loadingCandidates && minimum === null && <p role="status" className="text-xs">未能核实当前门槛，定向操作已暂停，请刷新。</p>}
            {!loadingCandidates && stale && <p role="status" className="text-xs text-amber-800 dark:text-amber-300">
              所选岗位、门槛或材料已变化。本批未启动，请取消勾选后重新核对。
            </p>}
            {candidates.length === 0 ? (
              <div className="rounded-lg border border-dashed p-5 text-center text-xs text-muted-foreground">
                当前筛选下没有岗位。可切换筛选，或使用上方「{boss ? '抓岗预览（不投递）' : `先抓 ${PLATFORM_LABELS[platform]} JD 并 AI 打分（不投递）`}」。
              </div>
            ) : (
              <div className="max-h-80 space-y-2 overflow-y-auto pr-1">
                {candidates.map((item) => {
                  const badge = DECISION_LABELS[item.decision] || { text: unscoredLabels[item.decision] || item.decision, cls: 'bg-muted text-muted-foreground' }
                  const canSelect = selectableCandidates.includes(item)
                  const checked = selected.has(item.id)
                  const issue = matchIssue(item, minimum)
                  return (
                    <div
                      key={item.id}
                      className={`rounded-lg border p-3 text-xs transition ${
                        checked ? 'border-primary bg-primary/5' : 'bg-background'
                      }`}
                    >
                      <div className="flex flex-wrap items-start justify-between gap-2">
                        <div className="flex min-w-0 items-start gap-2.5 [overflow-wrap:anywhere]">
                          {canSelect && (
                            <input
                              type="checkbox"
                              checked={checked}
                              disabled={deliveringSelected || loadingCandidates}
                              aria-label={`选择 ${item.companyName} · ${item.jobName}`}
                              onChange={() => toggleSelect(item)}
                              className="mt-1 h-4 w-4 cursor-pointer accent-primary"
                            />
                          )}
                          <div>
                            <div className="flex flex-wrap items-center gap-2">
                              <span className={`rounded px-1.5 py-0.5 text-[11px] font-semibold ${canSelect ? 'bg-primary text-primary-foreground' : 'bg-muted text-muted-foreground'}`}>
                                {scoreLabel(item)}
                              </span>
                              <span className={`rounded px-1.5 py-0.5 text-[11px] ${issue ? 'bg-muted text-muted-foreground' : badge.cls}`}>
                                {issue || badge.text}
                              </span>
                              <span className="text-muted-foreground">{jdLabel(item)}</span>
                              {item.resumeLabel && (
                                <span className="rounded bg-primary/10 px-1.5 py-0.5 text-[11px] text-primary">
                                  简历：{item.resumeLabel}
                                </span>
                              )}
                              {item.delivered === 1 && (
                                <span className="rounded bg-muted px-1.5 py-0.5 text-[11px] font-medium">
                                  {actionLabel(item)}
                                </span>
                              )}
                              <span className="text-sm font-semibold text-foreground">{item.jobName}</span>
                              {item.salary && <span className="font-medium text-primary">{item.salary}</span>}
                            </div>
                            <div className="mt-1 text-muted-foreground">
                              {item.companyName}
                              {item.location ? ` · ${item.location}` : ''}
                              {item.keyword ? ` · 词：${item.keyword}` : ''}
                            </div>
                            <BossSignals item={item} />
                            {item.deliveryReview?.blockedReason && !isClosedCandidate(item) &&
                              <p className="text-amber-800 dark:text-amber-300">暂停定向操作：{item.deliveryReview.blockedReason}</p>}
                            {item.matchedEvidence && (
                              <p className="mt-1 text-emerald-700 dark:text-emerald-400">匹配证据：{item.matchedEvidence}</p>
                            )}
                            {item.riskReason && item.riskReason !== '无' && (
                              <p className="mt-0.5 text-rose-600 dark:text-rose-400">风险/过滤：{item.riskReason}</p>
                            )}
                          </div>
                        </div>
                        <div className="flex shrink-0 items-center gap-2">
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
                          {candidateLink(item) && (
                            <a
                              href={candidateLink(item)}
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
      </CardContent>
    </Card>
  )
}
