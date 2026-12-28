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
import { bossDetailBlock, deliveryBlock, isDeliveryStatus, platformAction, postTask, type DeliveryStatus } from '@/lib/delivery-status'
import { BossCapacity, BossLastRun, BossSignals, OperationUsage, bossBlock, type BossQuota, type BossReport } from './BossStatus'
import DeliveryReviewDialog from './DeliveryReviewDialog'
import { SelectedBatchLink } from './SelectedDeliveryPanel'
import {
  actionLabel, candidateLink, canReviewCandidate, clearPoolPrompt, clearPoolReceipt, currentMinimum, deliveryRequest, isClosedCandidate, jdLabel,
  matchIssue, sameSelection, scoreLabel, unscoredLabels, type CandidateItem,
} from '@/lib/candidate-pool'

type PlatformKey = 'boss' | 'liepin' | '51job' | 'zhilian'

interface ResumeVersionItem {
  id: string
  label: string
}

interface MatchProfile {
  noAiKey?: boolean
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


interface ResumeMatchPanelProps {
  platform: PlatformKey
  isLoggedIn?: boolean
  isDelivering?: boolean
  statusRead: 'pending' | 'ready' | 'failed'
  stop: { pending: boolean; accepted: () => void }
  lastSummary?: string
  onDeliveryStateChange: (replace?: boolean) => Promise<void>
  boss?: {
    quota: BossQuota | null; lastRun?: BossReport; dirty: boolean; debugging: boolean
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
  statusRead,
  lastSummary,
  boss,
  stop: { pending: stopPending, accepted: onStopAccepted },
  onDeliveryStateChange,
}: ResumeMatchPanelProps) {
  const [profile, setProfile] = useState<MatchProfile>({
    boundVersionId: '',
    minScore: 70,
    pacePreset: 'balanced',
    paceLabel: '标准均衡',
    versions: [],
  })
  const [schedule, setSchedule] = useState<(DeliveryStatus & { enabled: boolean; timesText: string }) | null>()
  const summaryRequest = useRef<AbortController | null>(null)
  const profileRequest = useRef<AbortController | null>(null)
  const queueWasActive = useRef(false)
  const quotaCheckedFor = useRef<DeliveryStatus | null>(null)
  const [candidates, setCandidates] = useState<CandidateItem[]>([])
  const [total, setTotal] = useState(0)
  const request = useRef<AbortController | null>(null)
  const [loadingCandidates, setLoadingCandidates] = useState(false)
  const [filterChoice, setCandidateFilter] = useState<'all' | 'matched' | 'undelivered' | 'manual' | null>(null)
  const needsManual = profile.noAiKey || schedule?.noAiKey
  const candidateFilter = filterChoice ?? (needsManual ? 'manual' : 'matched')
  const [showPreview, setShowPreview] = useState(false)
  const [minimum, setMinimum] = useState<number | null>(null)
  const [selected, setSelected] = useState(new Map<number, CandidateItem>())
  const [reviewing, setReviewing] = useState<CandidateItem[] | null>(null)
  const [submitting, setSubmitting] = useState<'start' | 'scan' | 'deliver-selected' | 'stop' | 'clear' | null>(null)
  const [unknown, setUnknown] = useState('')
  const deliveringSelected = submitting === 'deliver-selected'
  const [notice, setNotice] = useState<{ text: string; error?: boolean; taskReceipt?: 'start' | 'stop' } | null>(null)
  const finishedAt = boss?.lastRun?.finishedAt ?? 0

  const loadGlobalSummary = useCallback(async (manual = false) => {
    summaryRequest.current?.abort()
    const controller = new AbortController()
    summaryRequest.current = controller
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)])
    const read = async (path: string) => {
      const response = await fetch(`${API_BASE}/api/match/${path}`, { cache: 'no-store', signal })
      return response.ok ? response.json() : null
    }
    // 停止不依赖策略摘要。摘要慢或暂不可用时保留原值，不占用提交锁，也不阻塞下一次进度读取。
    if (manual || !profileRequest.current || profileRequest.current.signal.aborted) {
      profileRequest.current?.abort()
      profileRequest.current = controller
      void read('profile').catch(() => null).then(pj => {
        if (!controller.signal.aborted && pj?.success === true && pj.data) {
          setProfile({ ...pj.data, versions: Array.isArray(pj.data.versions) ? pj.data.versions : [] })
        }
      }).finally(() => {
        if (profileRequest.current === controller) profileRequest.current = null
      })
    }
    try {
      const sj = await read('schedule').catch(() => null)
      if (controller.signal.aborted) return
      const current = sj?.success === true && typeof sj.data?.enabled === 'boolean' && typeof sj.data?.timesText === 'string' &&
        isDeliveryStatus(sj.data) ? sj.data : null
      setSchedule(current)
      if (current) {
        const active = current.busy || current.running
        if (queueWasActive.current && !active) {
          quotaCheckedFor.current = current
          void onDeliveryStateChange()
        }
        queueWasActive.current = active
      }
      if (manual && current) {
        setUnknown('')
        setNotice(null)
      } else {
        setNotice(prev => prev?.taskReceipt === 'start' ||
          (prev?.taskReceipt === 'stop' && current && !current.busy && !current.running) ? null : prev)
      }
    } finally {
      if (summaryRequest.current === controller) summaryRequest.current = null
    }
  }, [onDeliveryStateChange])

  const loadCandidates = useCallback(async () => {
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)])
    setLoadingCandidates(true)
    try {
      const params = new URLSearchParams({ platform, size: '25', review: 'true' })
      if (candidateFilter === 'matched') {
        params.set('decision', 'PENDING')
      } else if (candidateFilter === 'undelivered') {
        params.set('onlyUndelivered', 'true')
      } else if (candidateFilter === 'manual') {
        params.set('manual', 'true')
      }
      const res = await fetch(`${API_BASE}/api/match/candidates?${params}`, { cache: 'no-store', signal })
      if (!res.ok) throw new Error('读取候选列表失败')
      const json = await res.json()
      if (controller.signal.aborted) return
      if (!json?.success || !Array.isArray(json.items)) throw new Error('候选数据格式错误')
      const items: CandidateItem[] = json.items
      setCandidates(items)
      setTotal(json.total)
      setMinimum(currentMinimum(json.minScore))
    } catch {
      if (controller.signal.aborted) return
      setCandidates([])
      setMinimum(null)
      setSelected(new Map())
      setTotal(0)
      setNotice({ text: '读取候选预览失败，请刷新后重试。', error: true })
    } finally {
      if (request.current === controller) {
        request.current = null
        if (!controller.signal.aborted) setLoadingCandidates(false)
      }
    }
  }, [platform, candidateFilter])

  useEffect(() => {
    void loadCandidates()
    return () => request.current?.abort()
  }, [loadCandidates, isDelivering, finishedAt])

  useEffect(() => {
    if (!summaryRequest.current) void loadGlobalSummary()
  }, [loadGlobalSummary, isDelivering, finishedAt])
  useEffect(() => () => {
    summaryRequest.current?.abort()
    profileRequest.current?.abort()
    summaryRequest.current = null
    profileRequest.current = null
  }, [])

  const activeQueue = !!(schedule?.busy || schedule?.running)
  // 切回页面时仍显示上次进度。等本次进度返回，每份空闲快照最多触发一次矛盾额度复查。
  const checkIdleQuota = statusRead === 'ready' && !isDelivering && !deliveryBlock(schedule) &&
    boss?.quota?.remainingDeliveries === 0 && !boss.quota.deliveryRetryAt &&
    !boss.quota.activeAlert && !boss.quota.cardQuotaError
  useEffect(() => {
    if (!checkIdleQuota || !schedule || summaryRequest.current || quotaCheckedFor.current === schedule) return
    quotaCheckedFor.current = schedule
    void onDeliveryStateChange()
  }, [checkIdleQuota, schedule, onDeliveryStateChange])

  const pollProgress = isDelivering || schedule === null || activeQueue
  useEffect(() => {
    const refresh = () => {
      if (!request.current) void loadCandidates()
      if (!summaryRequest.current) void loadGlobalSummary()
    }
    window.addEventListener('focus', refresh)
    const timer = pollProgress ? window.setInterval(() => {
      refresh()
      // 队列可能刚轮到本平台；平台自身开始轮询后不再重复发起读取。
      if (activeQueue && !isDelivering && statusRead === 'ready') void onDeliveryStateChange(false)
    }, 5000) : undefined
    return () => { window.clearInterval(timer); window.removeEventListener('focus', refresh) }
  }, [pollProgress, activeQueue, isDelivering, statusRead, onDeliveryStateChange, loadCandidates, loadGlobalSummary])

  const submit = async (action: 'start' | 'scan' | 'deliver-selected' | 'stop', sameAccount = false) => {
    if (submitting || (action === 'stop' ? stopPending || !isDelivering : busy)) return
    if (action === 'scan' && previewBlock) return
    if (action === 'start' && (needsManual || schedule?.aiConfigError || selected.size || autoBlock || !window.confirm(
      `确认按已保存条件在${PLATFORM_LABELS[platform]}重新找岗？\n本轮最多操作 ${schedule?.deliverySlots} 个岗位。${platform === 'boss' || platform === 'liepin' ? '发起沟通，不代表已提交简历。' : '将在原站申请职位，请先核对平台简历。'}\n不会使用预览列表、勾选项或未保存的编辑。`
    ))) return
    if (action === 'deliver-selected' && (!sameAccount || !canConfirm || !reviewing)) return
    const payload = action === 'start' ? { confirmed: true } : action === 'scan' ? { maxPerKeyword: 20 }
      : action === 'deliver-selected' && reviewing ? { ...deliveryRequest(reviewing, candidateFilter === 'manual'), sameAccount } : undefined
    const label = { start: platformAction(platform), scan: '抓岗预览', 'deliver-selected': '定向操作', stop: '停止' }[action]
    setSubmitting(action)
    if (action === 'deliver-selected') setReviewing(null)
    setNotice(null)
    try {
      const reply = await postTask(`${API_BASE}/api/${platform}/${action}`, label, payload)
      if (reply.kind === 'unknown') {
        setUnknown(reply.text)
      } else if (reply.kind === 'accepted') {
        setNotice({ text: action === 'stop' ? '已请求停止，请等待当前任务退出。' : reply.text,
          taskReceipt: action === 'stop' ? 'stop' : 'start' })
        if (action === 'stop') onStopAccepted()
        if (action === 'scan') {
          if (needsManual && !selected.size) setCandidateFilter('manual')
          setShowPreview(true)
        }
      } else {
        setNotice({ text: reply.text, error: true })
      }
      if (action === 'deliver-selected' && (reply.kind !== 'rejected' || reply.code === 409)) {
        setSelected(new Map())
        void loadCandidates()
      }
      // 旧进度不能授权下次启动；平台已确认运行后，停止不必等待全局进度。
      setSchedule(undefined)
      void loadGlobalSummary()
      await onDeliveryStateChange()
    } finally {
      setSubmitting(null)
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
    const scope = PLATFORM_LABELS[platform]
    if (cannotClear || !window.confirm(clearPoolPrompt(scope))) return
    setSubmitting('clear')
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates?platform=${platform}`, { method: 'DELETE', signal: AbortSignal.timeout(30_000) })
      const data = await res.json()
      if (res.ok && data?.success === true) {
        const text = clearPoolReceipt(scope, data)
        setSelected(new Map())
        setNotice({ text })
        await loadCandidates()
      } else if (res.status === 409 && data?.success === false) {
        setNotice({ text: '未清空，请等待任务退出并核实操作记录。', error: true })
      } else {
        throw new Error('未收到清空回执')
      }
    } catch {
      setUnknown('未能确认清空结果，请刷新任务状态并核对候选列表，勿重复提交。')
    } finally {
      setSubmitting(null)
    }
  }

  const manualMode = candidateFilter === 'manual'
  const selectableCandidates = candidates.filter(item => item.platform === platform && canReviewCandidate(item, minimum, manualMode))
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
    (profile.versions.length > 0 ? profile.versions[0].label : needsManual ? '未绑定本机版本' : 'AI 简历简介')

  const isRecovery = profile.pacePreset === 'recovery'
  const busy = !isLoggedIn || statusRead !== 'ready' || isDelivering || !!submitting || !!unknown || !!boss?.dirty
  const previewBlock = deliveryBlock(schedule, 0) || bossBlock(boss?.quota, true, profile.previewReserve)
  const sharedBlock = deliveryBlock(schedule)
  const autoBlock = sharedBlock || !!boss?.debugging || bossBlock(boss?.quota)
  const unfinished = schedule?.selectedBatch?.items.filter(item => item.state === 'WAITING' || item.state === 'CHECKING' || item.state === 'DEFERRED')
  const selectionBlock = selected.size ? deliveryBlock(schedule, selected.size) ||
    (boss ? bossDetailBlock(selected.size, boss.quota) : '') : ''
  const cannotClear = !!submitting || !!unknown || statusRead !== 'ready' || isDelivering || !schedule || schedule.busy || schedule.running ||
    !!schedule.pendingDelivery || !!unfinished?.some(item => item.platform === platform)
  const canDeliver = !busy && !autoBlock && !selectionBlock && !loadingCandidates && !stale && selected.size > 0
  const canConfirm = canDeliver && reviewing?.length === selection.length &&
    reviewing.every(item => sameSelection(item, selected.get(item.id)))

  return (
    <Card className="border-primary/20 bg-card/95 shadow-sm">
      {reviewing && <DeliveryReviewDialog items={reviewing} minimum={minimum} disabled={!canConfirm}
        onFilled={updated => {
          const replace = (item: CandidateItem) => item.id === updated.id ? { ...item, ...updated } : item
          setCandidates(prev => prev.map(replace))
          setReviewing(prev => prev?.map(replace) ?? null)
          setSelected(prev => prev.has(updated.id) ? new Map(prev).set(updated.id, updated) : prev)
        }}
        onCancel={() => setReviewing(null)} onConfirm={(_, sameAccount) => void submit('deliver-selected', sameAccount)} />}
      <CardContent className="space-y-3 pt-4 pb-4">
        {boss && <>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-base font-semibold">本次运行</h2>
            <div className="flex items-center gap-2 text-xs">
              <span className={isLoggedIn ? 'text-primary' : 'text-amber-800 dark:text-amber-300'}>
                {isDelivering ? '任务运行中' : isLoggedIn ? 'BOSS 已登录' : '等待登录'}
              </span>
            </div>
          </div>
          <BossCapacity quota={boss.quota} reserve={profile.previewReserve} />
          <Link className="text-xs text-primary hover:underline" href="/candidates?platform=boss#reserve" prefetch={false}>调整预览预留次数</Link>
          <div className="grid gap-2 text-xs leading-5 sm:grid-cols-3">
            {[
              ['抓岗预览', `每个关键词最多查看 ${Math.min(20, boss.quota?.maxCardsPerKeyword ?? 20)} 条详情，不发消息。AI 评分可选。`],
              ['按规则找岗', needsManual ? '当前未接入 AI。请先预览，核对后再沟通。' : '重新找岗并发起沟通，不使用下方勾选。'],
              ['只沟通已选岗位', '整批核对一次。发起沟通不等于对方已收到简历。'],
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
              {needsManual ? '未接入 AI · 可本人核对' : `AI 门槛 ≥ ${minimum ?? '—'} 分`}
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
              定时：{!schedule || schedule.scheduleError ? '待核实' : schedule.enabled ? schedule.timesText : '未开启'}
            </span>
            <OperationUsage status={schedule} />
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

        {schedule?.aiConfigError && <p role="alert" className="text-sm text-destructive">{schedule.aiConfigError}</p>}
        {needsManual && <p className="text-sm leading-6 text-muted-foreground">
          无需 AI 密钥。先抓岗预览，再在「无 AI · 本人核对」勾选，一次核对整批后{platformAction(platform)}。
          {platform === 'boss' && '可在候选总池手写开场白，或使用已保存的默认问候。'}
        </p>}
        {unknown && <p role="alert" className="text-sm text-destructive">{unknown}</p>}
        <SelectedBatchLink status={schedule} platform={platform} />
        {!!unfinished?.length && !schedule?.selectedBatch?.items.some(item => item.platform === platform) &&
          <Link href="/candidates#selected-delivery" prefetch={false} className="text-sm text-primary underline">其他平台有未完成的定向任务，去核对</Link>}
        {schedule === null || statusRead === 'failed' ? <p role="status" className="text-sm text-amber-800 dark:text-amber-300">
          暂时无法读取任务进度，正在自动重查。不会重复提交，请勿重新启动。
        </p> : schedule?.busy || schedule?.running ? <p role="status" className="text-sm text-primary">
          任务进行中：{schedule.activeQueueLabel || '正在同步平台进度…'}
        </p> : !isDelivering && schedule?.pendingDelivery
          ? <p role="alert" className="text-sm text-amber-800 dark:text-amber-300">
              上次操作结果待核实，已保留额度并暂停投递。<Link href="/candidates" prefetch={false} className="font-medium underline">到候选岗位核实</Link>
            </p>
          : schedule && !isDelivering && sharedBlock && <p role="status" className="text-sm text-amber-800 dark:text-amber-300">投递暂停：{sharedBlock}</p>}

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
              disabled={busy || !!previewBlock}
              variant="outline"
              onClick={() => void submit('scan')}
            >
              <Filter className="mr-1.5 h-3.5 w-3.5" />
              {submitting === 'scan' ? '正在提交预览…' : boss ? '抓岗预览（AI 可选，不投递）' : `先抓 ${PLATFORM_LABELS[platform]} JD（AI 可选，不投递）`}
            </Button>
            {isDelivering
              ? <Button type="button" size="sm" variant="destructive" aria-label="停止投递" aria-busy={stopPending}
                  disabled={!!submitting || stopPending} onClick={() => void submit('stop')}>
                  {stopPending ? '正在停止…' : '停止投递'}
                </Button>
              : selected.size ? <Button type="button" size="sm" variant="secondary"
                  onClick={() => { setShowPreview(true); requestAnimationFrame(() => document.getElementById('platform-selected')?.focus()) }}>
                  查看已选与核对条件 ({selected.size})
                </Button> : needsManual ? <Button type="button" size="sm" onClick={() => {
                  setCandidateFilter('manual')
                  setShowPreview(true)
                  requestAnimationFrame(() => document.getElementById('platform-selected')?.focus())
                }}>核对无 AI 岗位</Button> : <Button type="button" size="sm" onClick={() => void submit('start')} disabled={busy || !!autoBlock || !!schedule?.aiConfigError}>
                  <Send aria-hidden />按规则重新找岗并{platformAction(platform)}
                </Button>}
            <Button size="sm" variant="ghost" type="button" disabled={!!submitting} onClick={() => {
              void onDeliveryStateChange()
              void loadGlobalSummary(true)
              void loadCandidates()
            }}><RefreshCw aria-hidden className="mr-1 size-3.5" />刷新任务状态</Button>
            <Link
              href={`/candidates?platform=${platform}${manualMode ? '&manual=true' : ''}`}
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
            {showPreview ? '收起本平台候选预览' : `快速预览本平台候选 (${candidates.length}/${total})`}
            {showPreview ? <ChevronUp className="ml-1 h-3.5 w-3.5" /> : <ChevronDown className="ml-1 h-3.5 w-3.5" />}
          </Button>
        </div>

        {boss && <BossLastRun report={boss.lastRun} />}
        {statusRead === 'ready' && !pollProgress && lastSummary && <p className="text-xs text-muted-foreground [overflow-wrap:anywhere]">最近一次任务（非当前状态）：{lastSummary}</p>}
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
          <div id="platform-selected" tabIndex={-1} className="scroll-mt-6 space-y-3 border-t pt-3 focus-visible:outline-primary">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-1.5 text-xs">
                {(['matched', 'manual', 'undelivered', 'all'] as const).map((f) => (
                  <button
                    key={f}
                    type="button"
                    disabled={submitting === 'clear'}
                    onClick={() => { if (f !== candidateFilter) { setSelected(new Map()); setCandidates([]); setCandidateFilter(f) } }}
                    className={`rounded-md border px-2.5 py-1 transition ${
                      candidateFilter === f
                        ? 'border-primary bg-primary/10 font-medium text-primary'
                        : 'border-border text-muted-foreground hover:text-foreground'
                    }`}
                  >
                    {f === 'matched' ? `仅达标 (≥${minimum ?? '—'}分)` : f === 'undelivered' ? '仅未操作' : f === 'manual' ? '无 AI · 本人核对' : '全部记录'}
                  </button>
                ))}
                <Button type="button" size="sm" variant="ghost" onClick={() => void loadCandidates()}>
                  <RefreshCw className={`mr-1 h-3.5 w-3.5 ${loadingCandidates ? 'animate-spin' : ''}`} />
                  刷新
                </Button>
                <Button type="button" size="sm" variant="ghost" disabled={cannotClear} onClick={() => void handleClearCandidates()}>
                  <Trash2 className="mr-1 h-3.5 w-3.5" />
                  清空
                </Button>
              </div>
              {manualMode && <p role="status" className="w-full rounded-md bg-primary/5 px-3 py-2 text-xs text-primary">
                仅列出抓岗时未启用 AI 评分的岗位。请打开原文核对要求，本次不会调用模型或生成匹配分。
              </p>}

              <div className="flex flex-wrap items-center gap-2">
                <Button type="button" size="sm" variant="outline" onClick={selectAllMatched}
                  disabled={loadingCandidates || deliveringSelected || stale || !selectableCandidates.length}>
                  {manualMode ? '全选待人工核对' : '全选达标未投'}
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
                  核对已选岗位 · {platformAction(platform)} ({selected.size})
                </Button>
              </div>
            </div>

            {!loadingCandidates && minimum === null && <p role="status" className="text-xs">未能核实当前门槛，定向操作已暂停，请刷新。</p>}
            {!sharedBlock && selectionBlock && <p role="status" className="text-xs text-amber-800 dark:text-amber-300">{selectionBlock}</p>}
            {!loadingCandidates && stale && <p role="status" className="text-xs text-amber-800 dark:text-amber-300">
              所选岗位、门槛或材料已变化。本批未启动，请取消勾选后重新核对。
            </p>}
            {candidates.length === 0 ? (
              <div className="rounded-lg border border-dashed p-5 text-center text-xs text-muted-foreground">
                当前筛选下没有岗位。可切换筛选，或使用上方「{boss ? '抓岗预览（AI 可选，不投递）' : `先抓 ${PLATFORM_LABELS[platform]} JD（AI 可选，不投递）`}」。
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
                            {item.retryReview && <p className="mt-1 text-amber-800 dark:text-amber-300">
                              上次回执不明，已排除在全选之外。
                              <a href={`/candidates?candidateId=${item.id}`} className="font-medium underline underline-offset-2">单独核对这一岗</a>
                            </p>}
                            {item.deliveryReview?.blockedReason && !isClosedCandidate(item) &&
                              <p className="text-amber-800 dark:text-amber-300">暂停定向操作：{item.deliveryReview.blockedReason}</p>}
                            {item.matchedEvidence && (
                              <p className="mt-1 text-emerald-700 dark:text-emerald-400">匹配证据：{item.matchedEvidence}</p>
                            )}
                            {item.decision !== 'NO_AI' && item.riskReason && item.riskReason !== '无' && (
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
