'use client'

import { useCallback, useEffect, useState } from 'react'
import ServiceSettingsLink from '@/app/ai-config/ServiceSettingsLink'
import {
  AlertTriangle,
  Ban,
  Building2,
  CheckCircle2,
  ClipboardPaste,
  Copy,
  ExternalLink,
  Eye,
  FileSearch,
  Loader2,
  MapPin,
  RefreshCw,
  Save,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Star,
  X,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { API_BASE } from '@/lib/api'

export type CompanyStance = 'NONE' | 'FAVORITE' | 'WATCH' | 'CAUTION' | 'BLOCKED'

interface RiskDimension {
  key: string
  label: string
  status: 'LOW' | 'MEDIUM' | 'HIGH'
  points: number
  evidences: string[]
}

interface CompanyDossierData {
  companyName: string
  stance: CompanyStance
  userNote: string
  profile: {
    companyName: string
    industry: string
    scale: string
    financingStage: string
    address: string
    introduce: string
    hrPosition: string
    hrActiveStatus: string
  }
  behavior: {
    postingCount: number
    platforms: string[]
    cities: string[]
    repostCount: number
    salaryChangeCount: number
    avgMonthlyK: number | null
    benefitTags: string[]
    redFlagTags: string[]
  }
  risk: {
    riskScore: number
    riskLevel: 'LOW' | 'MEDIUM' | 'HIGH'
    riskLevelLabel: string
    topAlert: string
    dimensions: RiskDimension[]
    interviewChecklist: string[]
  }
  registry: {
    establishedDate: string
    registeredCapital: string
    insuredCount: string
    operatingStatus: string
    legalRep: string
    litigationSummary: string
    registrySource: string
    registryUpdatedAt: string
  }
  aiReview: {
    businessModel: string
    verdict: string
    strengths: string[]
    riskHypotheses: string[]
    questionsToAsk: string[]
    cautionNote: string
  } | null
  aiReviewedAt: string
  registryApiConfigured: boolean
  postings: Array<{
    id: number
    platform: string
    jobName: string
    salary: string
    location: string
    decision: string
    score: number | null
    delivered: number
    jobUrl: string
    updatedAt: string
  }>
}

const STANCE_OPTIONS: Array<{ value: CompanyStance; label: string; icon: typeof Star; cls: string }> = [
  { value: 'FAVORITE', label: '心仪目标', icon: Star, cls: 'border-amber-400/60 bg-amber-500/15 text-amber-700 dark:text-amber-300' },
  { value: 'WATCH', label: '正常观察', icon: Eye, cls: 'border-primary/40 bg-primary/10 text-primary' },
  { value: 'CAUTION', label: '谨慎核实', icon: AlertTriangle, cls: 'border-orange-400/60 bg-orange-500/15 text-orange-700 dark:text-orange-300' },
  { value: 'BLOCKED', label: '永久拉黑', icon: Ban, cls: 'border-rose-400/60 bg-rose-500/15 text-rose-700 dark:text-rose-300' },
]

const PLATFORM_NAMES: Record<string, string> = {
  boss: 'BOSS直聘',
  liepin: '猎聘',
  '51job': '前程无忧',
  zhilian: '智联招聘',
}

function riskTone(level: 'LOW' | 'MEDIUM' | 'HIGH') {
  if (level === 'HIGH') return {
    badge: 'bg-rose-100 text-rose-800 border-rose-300 dark:bg-rose-950/70 dark:text-rose-200 dark:border-rose-700/60',
    ring: '#f43f5e',
    label: '高风险',
  }
  if (level === 'MEDIUM') return {
    badge: 'bg-amber-100 text-amber-900 border-amber-300 dark:bg-amber-950/70 dark:text-amber-200 dark:border-amber-700/60',
    ring: '#f59e0b',
    label: '需核实',
  }
  return {
    badge: 'bg-emerald-100 text-emerald-800 border-emerald-300 dark:bg-emerald-950/70 dark:text-emerald-200 dark:border-emerald-700/60',
    ring: '#10b981',
    label: '低风险',
  }
}

export function companyStanceLabel(stance?: string) {
  switch (stance) {
    case 'FAVORITE': return '⭐ 心仪'
    case 'WATCH': return '👀 观察'
    case 'CAUTION': return '⚠ 谨慎'
    case 'BLOCKED': return '🚫 已拉黑'
    default: return ''
  }
}

export default function CompanyDossierDrawer({
  companyName,
  candidateId,
  onClose,
  onUpdated,
}: {
  companyName: string
  candidateId?: number
  onClose: () => void
  onUpdated?: () => void
}) {
  const [data, setData] = useState<CompanyDossierData | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [saving, setSaving] = useState(false)
  const [aiBusy, setAiBusy] = useState(false)
  const [apiBusy, setApiBusy] = useState(false)
  const [parseBusy, setParseBusy] = useState(false)

  const [stance, setStance] = useState<CompanyStance>('NONE')
  const [userNote, setUserNote] = useState('')
  const [establishedDate, setEstablishedDate] = useState('')
  const [registeredCapital, setRegisteredCapital] = useState('')
  const [insuredCount, setInsuredCount] = useState('')
  const [operatingStatus, setOperatingStatus] = useState('')
  const [legalRep, setLegalRep] = useState('')
  const [litigationSummary, setLitigationSummary] = useState('')
  const [pasteOpen, setPasteOpen] = useState(false)
  const [pasteText, setPasteText] = useState('')
  const [copiedKey, setCopiedKey] = useState('')

  const hydrate = useCallback((d: CompanyDossierData) => {
    setData(d)
    setStance(d.stance || 'NONE')
    setUserNote(d.userNote || '')
    setEstablishedDate(d.registry.establishedDate || '')
    setRegisteredCapital(d.registry.registeredCapital || '')
    setInsuredCount(d.registry.insuredCount || '')
    setOperatingStatus(d.registry.operatingStatus || '')
    setLegalRep(d.registry.legalRep || '')
    setLitigationSummary(d.registry.litigationSummary || '')
  }, [])

  const load = useCallback(async () => {
    setLoading(true)
    setError('')
    try {
      const qs = new URLSearchParams({ name: companyName })
      if (candidateId) qs.set('candidateId', String(candidateId))
      const res = await fetch(`${API_BASE}/api/company/dossier?${qs.toString()}`, { cache: 'no-store' })
      const json = await res.json()
      if (!res.ok || !json?.success) throw new Error(json?.message || '无法加载企业档案')
      hydrate(json.data as CompanyDossierData)
    } catch (e) {
      setError(e instanceof Error ? e.message : '加载企业档案失败')
    } finally {
      setLoading(false)
    }
  }, [companyName, candidateId, hydrate])

  useEffect(() => {
    void load()
  }, [load])

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  async function saveChanges(nextStance?: CompanyStance, syncBlacklist = false) {
    setSaving(true)
    setError('')
    setNotice('')
    try {
      const res = await fetch(`${API_BASE}/api/company/dossier`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          companyName,
          candidateId,
          stance: nextStance ?? stance,
          userNote,
          establishedDate,
          registeredCapital,
          insuredCount,
          operatingStatus,
          legalRep,
          litigationSummary,
          syncBlacklist,
        }),
      })
      const json = await res.json()
      if (!res.ok || !json?.success) throw new Error(json?.message || '保存失败')
      hydrate(json.data as CompanyDossierData)
      setNotice(syncBlacklist ? '已保存企业档案并同步至四平台共享黑名单。' : '企业档案与避坑备注已保存，全平台同公司岗位将同步展示。')
      onUpdated?.()
    } catch (e) {
      setError(e instanceof Error ? e.message : '保存失败')
    } finally {
      setSaving(false)
    }
  }

  async function handleParseAndSave() {
    if (!pasteText.trim()) return
    setParseBusy(true)
    setError('')
    setNotice('')
    try {
      const res = await fetch(`${API_BASE}/api/company/dossier/parse-text`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ companyName, rawText: pasteText, save: true }),
      })
      const json = await res.json()
      if (!res.ok || !json?.success) throw new Error(json?.message || '解析失败')
      if (json.data?.dossier) hydrate(json.data.dossier as CompanyDossierData)
      const count = Number(json.data?.extractedCount ?? 0)
      setNotice(count > 0 ? `已从粘贴文本提取并归档 ${count} 项工商字段，风险测评已实时重算。` : '未识别到常见工商字段（如成立日期/参保人数/注册资本），请直接在上方表单手动填写。')
      if (count > 0) {
        setPasteText('')
        setPasteOpen(false)
        onUpdated?.()
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : '解析失败')
    } finally {
      setParseBusy(false)
    }
  }

  async function handleAiReview() {
    setAiBusy(true)
    setError('')
    setNotice('')
    try {
      const res = await fetch(`${API_BASE}/api/company/dossier/ai-review`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ companyName, candidateId }),
      })
      const json = await res.json()
      if (!res.ok || !json?.success) throw new Error(json?.message || 'AI 企业深评失败')
      hydrate(json.data as CompanyDossierData)
      setNotice('AI 企业深度背调已生成并永久缓存到本机，同公司其他岗位将直接复用。')
      onUpdated?.()
    } catch (e) {
      setError(e instanceof Error ? e.message : 'AI 企业深评失败')
    } finally {
      setAiBusy(false)
    }
  }

  async function refreshRegistryStatus() {
    setApiBusy(true)
    try {
      const res = await fetch(API_BASE + '/api/company/registry-config', { cache: 'no-store' })
      const json = await res.json()
      if (!res.ok || !json.success || typeof json.data?.configured !== 'boolean') throw new Error()
      setData(prev => prev && { ...prev, registryApiConfigured: json.data.configured })
    } catch {
      setData(prev => prev && { ...prev, registryApiConfigured: false })
      setError('未能重新读取工商配置，请检查本机授权后再打开设置。企业档案输入已保留。')
    } finally {
      setApiBusy(false)
    }
  }

  async function handleFetchOfficialRegistry() {
    setApiBusy(true)
    setError('')
    setNotice('')
    try {
      const res = await fetch(`${API_BASE}/api/company/dossier/fetch-registry`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ companyName, candidateId }),
      })
      const json = await res.json()
      if (!res.ok || !json?.success) throw new Error(json?.message || '拉取工商数据失败')
      hydrate(json.data as CompanyDossierData)
      setNotice('已通过已配置的合规工商 API 拉取并缓存企业工商档案。')
      onUpdated?.()
    } catch (e) {
      setError(e instanceof Error ? e.message : '拉取工商数据失败')
    } finally {
      setApiBusy(false)
    }
  }

  async function copyLines(key: string, text: string) {
    try {
      await navigator.clipboard.writeText(text)
      setCopiedKey(key)
      setTimeout(() => setCopiedKey(prev => prev === key ? '' : prev), 1800)
    } catch {
      setError('剪贴板写入失败，请手动选中复制。')
    }
  }

  const encoded = encodeURIComponent(companyName.trim())
  const externalLinks = [
    { label: '企查查', href: `https://www.qcc.com/web/search?key=${encoded}` },
    { label: '天眼查', href: `https://www.tianyancha.com/search?key=${encoded}` },
    { label: '国家企业信用公示', href: 'https://www.gsxt.gov.cn/' },
    { label: '看准网口碑', href: `https://www.kanzhun.com/search/?q=${encoded}&type=company` },
  ]

  const tone = data ? riskTone(data.risk.riskLevel) : riskTone('LOW')
  const score = data?.risk.riskScore ?? 0
  const circumference = 2 * Math.PI * 22
  const dashOffset = circumference * (1 - Math.min(100, Math.max(4, score)) / 100)

  return (
    <div
      className="fixed inset-0 z-50 flex justify-end bg-black/45 backdrop-blur-[3px]"
      role="dialog"
      aria-modal="true"
      aria-label={`企业档案与风险测评：${companyName}`}
      tabIndex={-1}
      onClick={(e) => { if (e.target === e.currentTarget) onClose() }}
      onKeyDown={(e) => { if (e.key === 'Escape') onClose() }}
    >
      <div className="flex h-full w-full max-w-2xl flex-col border-l border-border bg-card/95 text-foreground shadow-2xl backdrop-blur-xl">
        {/* 顶栏 */}
        <div className="flex items-start justify-between gap-3 border-b border-border px-5 py-4">
          <div className="min-w-0 space-y-1">
            <div className="flex flex-wrap items-center gap-2">
              <Building2 className="size-4 shrink-0 text-primary" aria-hidden />
              <h2 className="truncate text-base font-bold">{companyName}</h2>
              {data && (
                <span className={`inline-flex items-center rounded-full border px-2 py-0.5 text-[11px] font-semibold ${tone.badge}`}>
                  {data.risk.riskLevelLabel} · {data.risk.riskScore} 分
                </span>
              )}
            </div>
            <p className="text-xs text-muted-foreground">
              本机四平台企业画像、五维风险测评与工商背调缓存（按公司维度全局共享）
            </p>
          </div>
          <Button type="button" size="icon" variant="ghost" aria-label="关闭企业档案" onClick={onClose}>
            <X className="size-4" />
          </Button>
        </div>

        {/* 主内容区 */}
        <div className="flex-1 space-y-4 overflow-y-auto px-5 py-4 text-xs">
          {loading ? (
            <div className="flex items-center justify-center gap-2 py-16 text-sm text-muted-foreground">
              <Loader2 className="size-4 animate-spin text-primary" />
              正在聚合本机四平台企业数据并计算五维风险…
            </div>
          ) : !data ? (
            <div className="rounded-xl border border-destructive/40 bg-destructive/10 p-4 text-destructive">
              {error || '无法读取企业档案。'}
            </div>
          ) : (
            <>
              {error && (
                <div role="alert" className="rounded-lg border border-destructive/40 bg-destructive/10 px-3 py-2 text-destructive">
                  {error}
                </div>
              )}
              {notice && (
                <div role="status" className="rounded-lg border border-emerald-400/40 bg-emerald-500/10 px-3 py-2 text-emerald-700 dark:text-emerald-300">
                  {notice}
                </div>
              )}

              {/* 1. 公司态度标签 + 风险评分总览 */}
              <div className="grid gap-3 rounded-xl border border-border bg-muted/35 p-3.5 sm:grid-cols-[auto_minmax(0,1fr)]">
                <div className="flex items-center gap-3">
                  <div className="relative grid size-14 shrink-0 place-items-center">
                    <svg viewBox="0 0 56 56" className="size-14 -rotate-90" aria-hidden>
                      <circle cx="28" cy="28" r="22" fill="none" stroke="currentColor" strokeWidth="5" className="text-muted-foreground/20" />
                      <circle
                        cx="28" cy="28" r="22" fill="none"
                        stroke={tone.ring}
                        strokeWidth="5"
                        strokeLinecap="round"
                        strokeDasharray={circumference}
                        strokeDashoffset={dashOffset}
                      />
                    </svg>
                    <span className="absolute text-sm font-bold tabular-nums">{data.risk.riskScore}</span>
                  </div>
                  <div className="space-y-0.5 sm:hidden">
                    <div className="font-semibold">风险指数：{data.risk.riskLevelLabel}</div>
                    <div className="text-muted-foreground">越低越安全（0–29 低 / 30–59 中 / 60+ 高）</div>
                  </div>
                </div>
                <div className="min-w-0 space-y-2">
                  <div className="hidden flex-wrap items-center justify-between gap-1 sm:flex">
                    <span className="font-semibold">综合风险指数：{data.risk.riskScore} / 100（{data.risk.riskLevelLabel}）</span>
                    <span className="text-[11px] text-muted-foreground">0–29 低 · 30–59 需核实 · 60+ 高风险</span>
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5">
                    {STANCE_OPTIONS.map((opt) => {
                      const Icon = opt.icon
                      const active = stance === opt.value
                      return (
                        <button
                          key={opt.value}
                          type="button"
                          disabled={saving}
                          onClick={() => {
                            const next: CompanyStance = active ? 'NONE' : opt.value
                            setStance(next)
                            void saveChanges(next, next === 'BLOCKED')
                          }}
                          className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-1 text-[11px] font-medium transition ${active ? opt.cls : 'border-border bg-card text-muted-foreground hover:border-primary/40 hover:text-foreground'}`}
                        >
                          <Icon className="size-3" />
                          {opt.label}
                        </button>
                      )
                    })}
                  </div>
                </div>
              </div>

              {/* 2. 企业基本盘与本机四平台招聘行为画像（0-Token 现成数据） */}
              <section className="space-y-2.5 rounded-xl border border-border bg-card/70 p-3.5">
                <div className="flex items-center justify-between gap-2">
                  <h3 className="flex items-center gap-1.5 text-sm font-semibold">
                    <Building2 className="size-4 text-primary" aria-hidden />
                    本机采集的企业画像与招聘行为
                  </h3>
                  <span className="text-[11px] text-muted-foreground">0-Token · 本机四平台聚合</span>
                </div>
                <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                  <div className="rounded-lg bg-muted/45 px-2.5 py-2">
                    <div className="text-[11px] text-muted-foreground">行业 / 规模</div>
                    <div className="mt-0.5 font-semibold">{data.profile.industry || '待补充'}{data.profile.scale ? ` · ${data.profile.scale}` : ''}</div>
                  </div>
                  <div className="rounded-lg bg-muted/45 px-2.5 py-2">
                    <div className="text-[11px] text-muted-foreground">融资阶段</div>
                    <div className="mt-0.5 font-semibold">{data.profile.financingStage || '未标注'}</div>
                  </div>
                  <div className="rounded-lg bg-muted/45 px-2.5 py-2">
                    <div className="text-[11px] text-muted-foreground">本机在招 / 均薪</div>
                    <div className="mt-0.5 font-semibold tabular-nums">
                      {data.behavior.postingCount} 岗{data.behavior.avgMonthlyK ? ` · 约 ${data.behavior.avgMonthlyK}K` : ''}
                    </div>
                  </div>
                  <div className="rounded-lg bg-muted/45 px-2.5 py-2">
                    <div className="text-[11px] text-muted-foreground">疑似重发 / 调薪</div>
                    <div className={`mt-0.5 font-semibold tabular-nums ${data.behavior.repostCount > 0 ? 'text-amber-700 dark:text-amber-300' : ''}`}>
                      重发 {data.behavior.repostCount} · 变动 {data.behavior.salaryChangeCount}
                    </div>
                  </div>
                </div>
                {(data.profile.address || data.profile.hrPosition || data.behavior.platforms.length > 0) && (
                  <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-muted-foreground">
                    {data.profile.address && (
                      <span className="inline-flex items-center gap-1"><MapPin className="size-3.5 shrink-0 text-primary" />{data.profile.address}</span>
                    )}
                    {data.profile.hrPosition && <span>招聘者角色：{data.profile.hrPosition}</span>}
                    {data.behavior.platforms.length > 0 && (
                      <span>覆盖渠道：{data.behavior.platforms.map(p => PLATFORM_NAMES[p] || p).join(' / ')}</span>
                    )}
                  </div>
                )}
                {data.profile.introduce && (
                  <details className="rounded-lg border border-border/70 bg-muted/25 px-3 py-2">
                    <summary className="cursor-pointer font-medium text-primary">查看平台采集的企业简介</summary>
                    <p className="mt-1.5 whitespace-pre-wrap leading-relaxed text-muted-foreground">{data.profile.introduce}</p>
                  </details>
                )}
              </section>

              {/* 3. 五维风险测评明细 + 排雷必问清单 */}
              <section className="space-y-2.5 rounded-xl border border-border bg-card/70 p-3.5">
                <h3 className="flex items-center gap-1.5 text-sm font-semibold">
                  <ShieldAlert className="size-4 text-primary" aria-hidden />
                  五维企业与用工风险测评明细
                </h3>
                <div className="grid gap-2 sm:grid-cols-2">
                  {data.risk.dimensions.map((dim) => {
                    const dt = riskTone(dim.status)
                    return (
                      <div key={dim.key} className="rounded-lg border border-border/80 bg-background/70 p-2.5">
                        <div className="flex items-center justify-between gap-2">
                          <span className="font-semibold">{dim.label}</span>
                          <span className={`rounded-full border px-2 py-0.5 text-[10px] font-semibold ${dt.badge}`}>
                            {dt.label} (+{dim.points})
                          </span>
                        </div>
                        <ul className="mt-1.5 space-y-1 text-muted-foreground">
                          {dim.evidences.map((ev, idx) => (
                            <li key={idx} className="leading-relaxed">• {ev}</li>
                          ))}
                        </ul>
                      </div>
                    )
                  })}
                </div>
                <div className="rounded-lg border border-primary/20 bg-primary/5 p-3">
                  <div className="flex items-center justify-between gap-2">
                    <span className="font-semibold text-foreground">沟通 / 面试排雷必问清单</span>
                    <Button
                      type="button"
                      size="sm"
                      variant="ghost"
                      className="h-7 px-2 text-[11px]"
                      onClick={() => void copyLines('checklist', data.risk.interviewChecklist.map((q, i) => `${i + 1}. ${q}`).join('\n'))}
                    >
                      {copiedKey === 'checklist' ? <CheckCircle2 className="mr-1 size-3 text-emerald-500" /> : <Copy className="mr-1 size-3" />}
                      {copiedKey === 'checklist' ? '已复制' : '一键复制'}
                    </Button>
                  </div>
                  <ul className="mt-1.5 space-y-1 text-muted-foreground">
                    {data.risk.interviewChecklist.map((q, i) => (
                      <li key={i} className="leading-relaxed">{i + 1}. {q}</li>
                    ))}
                  </ul>
                </div>
              </section>

              {/* 4. 工商档案与外部背调归档（站内展示 + 可选 API + 粘贴解析 + 外链快捷条） */}
              <section className="space-y-3 rounded-xl border border-border bg-card/70 p-3.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h3 className="flex items-center gap-1.5 text-sm font-semibold">
                    <FileSearch className="size-4 text-primary" aria-hidden />
                    工商档案
                  </h3>
                  <div className="flex flex-wrap items-center gap-1.5">
                    <Button type="button" size="sm" variant={data.registryApiConfigured ? 'outline' : 'default'}
                      aria-expanded={pasteOpen} onClick={() => setPasteOpen(prev => !prev)}>
                      <ClipboardPaste className="mr-1 size-3" />
                      {pasteOpen ? '收起粘贴解析' : '粘贴企查查文本解析'}
                    </Button>
                    {data.registryApiConfigured && (
                      <Button type="button" size="sm" variant="outline" disabled={apiBusy} onClick={() => void handleFetchOfficialRegistry()}>
                        {apiBusy ? <Loader2 className="mr-1 size-3 animate-spin" /> : <RefreshCw className="mr-1 size-3" />}
                        拉取工商 API
                      </Button>
                    )}
                    <ServiceSettingsLink
                      section="registry"
                      onReturn={refreshRegistryStatus}
                      className="inline-flex h-7 items-center rounded-md border border-border px-2 text-[11px] text-muted-foreground hover:border-primary/40 hover:text-primary"
                    >
                      配置工商 API ↗
                    </ServiceSettingsLink>
                  </div>
                </div>

                <p className="text-xs leading-5 text-muted-foreground">手填或粘贴无需密钥。先核对企业全称，再归档到「{companyName}」。外部网站可能要求登录。</p>
                <div className="flex flex-wrap items-center gap-1.5 text-[11px]">
                  <span className="text-muted-foreground">快速核查源：</span>
                  {externalLinks.map(l => (
                    <a
                      key={l.label}
                      href={l.href}
                      target="_blank"
                      rel="noopener noreferrer"
                      referrerPolicy="no-referrer"
                      className="inline-flex items-center gap-1 rounded-full border border-border bg-background px-2.5 py-0.5 text-primary hover:border-primary/50"
                    >
                      {l.label}<ExternalLink className="size-2.5" />
                    </a>
                  ))}
                </div>

                {pasteOpen && (
                  <div className="space-y-2 rounded-lg border border-primary/30 bg-primary/5 p-3">
                    <p className="text-muted-foreground">
                      粘贴有权使用的企业概况，不要包含账号、联系方式或密钥。点击下方按钮后，本机将提取并保存成立时间、参保人数、注册资本等字段。保存后请核对结果。
                    </p>
                    <textarea
                      rows={4}
                      value={pasteText}
                      onChange={e => setPasteText(e.target.value)}
                      placeholder="例如：法定代表人：张三 成立日期：2018-06-15 注册资本：1000万元人民币 参保人数：86人 经营状态：存续 司法案件：2条..."
                      className="w-full rounded-md border bg-background p-2 text-xs"
                    />
                    <div className="flex items-center gap-2">
                      <Button type="button" size="sm" disabled={parseBusy || !pasteText.trim()} onClick={() => void handleParseAndSave()}>
                        {parseBusy ? <Loader2 className="mr-1 size-3 animate-spin" /> : <Sparkles className="mr-1 size-3" />}
                        解析并归档到本公司
                      </Button>
                    </div>
                  </div>
                )}

                <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
                  <label className="space-y-1">
                    <span className="text-[11px] text-muted-foreground">成立日期</span>
                    <input value={establishedDate} onChange={e => setEstablishedDate(e.target.value)} placeholder="如 2018-05-12" className="h-8 w-full rounded-md border bg-background px-2 text-xs" />
                  </label>
                  <label className="space-y-1">
                    <span className="text-[11px] text-muted-foreground">参保人数（避坑空壳）</span>
                    <input value={insuredCount} onChange={e => setInsuredCount(e.target.value)} placeholder="如 85人" className="h-8 w-full rounded-md border bg-background px-2 text-xs" />
                  </label>
                  <label className="space-y-1">
                    <span className="text-[11px] text-muted-foreground">注册资本</span>
                    <input value={registeredCapital} onChange={e => setRegisteredCapital(e.target.value)} placeholder="如 1000万元" className="h-8 w-full rounded-md border bg-background px-2 text-xs" />
                  </label>
                  <label className="space-y-1">
                    <span className="text-[11px] text-muted-foreground">经营状态</span>
                    <input value={operatingStatus} onChange={e => setOperatingStatus(e.target.value)} placeholder="如 存续" className="h-8 w-full rounded-md border bg-background px-2 text-xs" />
                  </label>
                  <label className="space-y-1">
                    <span className="text-[11px] text-muted-foreground">法定代表人</span>
                    <input value={legalRep} onChange={e => setLegalRep(e.target.value)} placeholder="可选" className="h-8 w-full rounded-md border bg-background px-2 text-xs" />
                  </label>
                  <label className="space-y-1 sm:col-span-3">
                    <span className="text-[11px] text-muted-foreground">司法 / 劳动仲裁 / 失信限高摘要</span>
                    <input value={litigationSummary} onChange={e => setLitigationSummary(e.target.value)} placeholder="如：劳动争议 2 条 / 无明显异常" className="h-8 w-full rounded-md border bg-background px-2 text-xs" />
                  </label>
                </div>
              </section>

              {/* 5. AI 企业深度背调 */}
              <section className="space-y-2.5 rounded-xl border border-border bg-card/70 p-3.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h3 className="flex items-center gap-1.5 text-sm font-semibold">
                    <Sparkles className="size-4 text-primary" aria-hidden />
                    AI 企业深度背调与业务分析
                  </h3>
                  <Button type="button" size="sm" variant="outline" disabled={aiBusy} onClick={() => void handleAiReview()}>
                    {aiBusy ? <Loader2 className="mr-1 size-3 animate-spin" /> : <Sparkles className="mr-1 size-3" />}
                    {aiBusy ? '分析中…' : data.aiReview ? '重新生成 AI 深评' : '一键生成 AI 企业深评'}
                  </Button>
                </div>
                {data.aiReview ? (
                  <div className="space-y-2.5 rounded-lg border border-border/70 bg-background/70 p-3">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <span className="rounded-full bg-primary/10 px-2.5 py-0.5 font-semibold text-primary">
                        综合结论：{data.aiReview.verdict}
                      </span>
                      {data.aiReviewedAt && <span className="text-[11px] text-muted-foreground">更新于 {data.aiReviewedAt.replace('T', ' ').slice(0, 16)}</span>}
                    </div>
                    <p className="leading-relaxed text-foreground">{data.aiReview.businessModel}</p>
                    {data.aiReview.strengths.length > 0 && (
                      <div>
                        <div className="font-semibold text-emerald-700 dark:text-emerald-300">可见亮点</div>
                        <ul className="mt-1 space-y-0.5 text-muted-foreground">
                          {data.aiReview.strengths.map((s, i) => <li key={i}>• {s}</li>)}
                        </ul>
                      </div>
                    )}
                    {data.aiReview.riskHypotheses.length > 0 && (
                      <div>
                        <div className="font-semibold text-rose-700 dark:text-rose-300">潜在雷点假设</div>
                        <ul className="mt-1 space-y-0.5 text-muted-foreground">
                          {data.aiReview.riskHypotheses.map((s, i) => <li key={i}>• {s}</li>)}
                        </ul>
                      </div>
                    )}
                    {data.aiReview.questionsToAsk.length > 0 && (
                      <div>
                        <div className="font-semibold text-primary">建议反问面试官</div>
                        <ul className="mt-1 space-y-0.5 text-muted-foreground">
                          {data.aiReview.questionsToAsk.map((s, i) => <li key={i}>{i + 1}. {s}</li>)}
                        </ul>
                      </div>
                    )}
                    <p className="text-[11px] text-muted-foreground">{data.aiReview.cautionNote}</p>
                  </div>
                ) : (
                  <p className="text-muted-foreground">
                    点击上方按钮将复用你在「AI 与通知」配置的模型，基于该公司已抓取的 JD 与简介输出业务模式判断、潜在雷点与反问清单（结果保存在本机，不重复消耗额度）。
                  </p>
                )}
              </section>

              {/* 6. 个人避坑备忘录 */}
              <section className="space-y-2 rounded-xl border border-border bg-card/70 p-3.5">
                <h3 className="flex items-center gap-1.5 text-sm font-semibold">
                  <ShieldCheck className="size-4 text-primary" aria-hidden />
                  个人避坑备忘录（四平台共享）
                </h3>
                <textarea
                  rows={3}
                  value={userNote}
                  onChange={e => setUserNote(e.target.value)}
                  placeholder="记录面试体验、薪资结构、加班实情或脉脉口碑，下次任何平台刷到该公司都会直接提醒你…"
                  className="w-full rounded-md border bg-background p-2.5 text-xs leading-relaxed"
                />
                <div className="flex justify-end">
                  <Button type="button" size="sm" disabled={saving} onClick={() => void saveChanges()}>
                    {saving ? <Loader2 className="mr-1 size-3 animate-spin" /> : <Save className="mr-1 size-3" />}
                    保存企业档案与备注
                  </Button>
                </div>
              </section>

              {/* 7. 本公司在本机收录的全部岗位 */}
              {data.postings.length > 0 && (
                <section className="space-y-2 rounded-xl border border-border bg-card/70 p-3.5">
                  <h3 className="text-sm font-semibold">该公司在本机收录的全部岗位（{data.postings.length}）</h3>
                  <ul className="divide-y divide-border/70">
                    {data.postings.map(p => (
                      <li key={p.id} className="flex flex-wrap items-center justify-between gap-2 py-2">
                        <div className="min-w-0">
                          <span className="font-medium text-foreground">{p.jobName}</span>
                          <span className="ml-2 font-semibold text-primary">{p.salary || '面议'}</span>
                          <div className="text-[11px] text-muted-foreground">
                            {PLATFORM_NAMES[p.platform] || p.platform}{p.location ? ` · ${p.location}` : ''}
                            {p.score != null && p.score > 0 ? ` · ${p.score}分` : ''}
                            {p.delivered === 1 ? ' · 已操作' : ''}
                          </div>
                        </div>
                        {p.jobUrl && (
                          <a href={p.jobUrl} target="_blank" rel="noreferrer" className="text-[11px] text-primary hover:underline">
                            原JD ↗
                          </a>
                        )}
                      </li>
                    ))}
                  </ul>
                </section>
              )}
            </>
          )}
        </div>
      </div>
    </div>
  )
}
