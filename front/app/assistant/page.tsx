'use client'

import { useCallback, useEffect, useState } from 'react'
import Link from 'next/link'
import {
  AlertTriangle,
  ArrowLeft,
  CheckCircle2,
  Copy,
  FileEdit,
  Loader2,
  MessageSquareQuote,
  Mic,
  RefreshCw,
  ShieldCheck,
  Sparkles,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Textarea } from '@/components/ui/textarea'
import { API_BASE } from '@/lib/api'
import { jdLabel, scoreLabel, type CandidateItem as CandidateOption } from '@/lib/candidate-pool'

type AssistantTab = 'tailor' | 'reply' | 'interview'


interface TailorResult {
  targetCompany?: string
  targetTitle?: string
  resumeLabel?: string
  matchedHighlights: string[]
  tailoredBullets: Array<{ section: string; beforeHint: string; rewritten: string }>
  honestGaps: string[]
  atsKeywords: string[]
  cautionNote?: string
  benefitTags?: string[]
  redFlagTags?: string[]
}

interface HrReplyResult {
  replies: Array<{ style: string; tag: string; content: string; tip: string }>
}

interface InterviewQuestion {
  id: number
  category: string
  question: string
  intent: string
  keyPoints: string[]
}

interface EvaluationResult {
  score: number
  level: string
  strengths: string[]
  weaknesses: string[]
  starCheck: { situation: boolean; task: boolean; action: boolean; result: boolean }
  improvedAnswer: string
}

const HR_PRESETS = [
  { label: '问离职原因', text: '看到您目前在看新机会，方便简单聊聊离职原因以及下一份工作最看重什么吗？' },
  { label: '压薪资/问期望', text: '您的经历挺匹配的，方便问下目前薪资和期望薪资范围吗？我们这个岗位预算大概在 20-26K。' },
  { label: '约技术面试', text: '业务负责人看了您的简历觉得挺合适，请问明天下午 2 点或 4 点方便安排一场 40 分钟的视频初面吗？' },
  { label: '追问核心技术栈', text: '我们团队核心场景有高并发治理和 AI 工程落地，您在简历里的项目大概是什么体量，自己主导了哪一块？' },
]

export default function CareerAssistantPage() {
  const [tab, setTab] = useState<AssistantTab>('tailor')
  const [candidates, setCandidates] = useState<CandidateOption[]>([])
  const [selectedCandidateId, setSelectedCandidateId] = useState<string>('')
  const [loadingCandidates, setLoadingCandidates] = useState(true)
  const [company, setCompany] = useState('')
  const [jobTitle, setJobTitle] = useState('')
  const [jdText, setJdText] = useState('')
  const [notice, setNotice] = useState<{ text: string; isError?: boolean } | null>(null)

  // 模式 1：定向改简历
  const [tailorBusy, setTailorBusy] = useState(false)
  const [tailorData, setTailorData] = useState<TailorResult | null>(null)

  // 模式 2：HR 回复起草器
  const [hrMessage, setHrMessage] = useState('')
  const [hrIntent, setHrIntent] = useState('')
  const [replyBusy, setReplyBusy] = useState(false)
  const [replyData, setReplyData] = useState<HrReplyResult | null>(null)

  // 模式 3：模拟面试官
  const [questionBusy, setQuestionBusy] = useState(false)
  const [questions, setQuestions] = useState<InterviewQuestion[]>([])
  const [activeQuestionIdx, setActiveQuestionIdx] = useState<number>(0)
  const [userAnswer, setUserAnswer] = useState('')
  const [evalBusy, setEvalBusy] = useState(false)
  const [evalResult, setEvalResult] = useState<EvaluationResult | null>(null)

  const showNotice = useCallback((text: string, isError = false) => {
    setNotice({ text, isError })
  }, [])

  const applyCandidate = useCallback((item: CandidateOption | undefined) => {
    if (!item) return
    setSelectedCandidateId(String(item.id))
    setCompany(item.companyName || '')
    setJobTitle(item.jobName || '')
    setJdText(item.jdSummary || '')
    setTailorData(null)
    setReplyData(null)
    setQuestions([])
    setEvalResult(null)
    setNotice(null)
  }, [])

  const loadCandidates = useCallback(async (refreshId?: string, signal?: AbortSignal) => {
    setLoadingCandidates(true)
    try {
      const params = new URLSearchParams(window.location.search)
      const cid = refreshId ?? params.get('candidateId')
      const urlTab = params.get('tab')
      if (refreshId === undefined && (urlTab === 'tailor' || urlTab === 'reply' || urlTab === 'interview')) {
        setTab(urlTab)
      }
      const read = async (query: string): Promise<CandidateOption[]> => {
        const res = await fetch(`${API_BASE}/api/match/candidates?${query}`, { signal, cache: 'no-store' })
        if (!res.ok) throw new Error('无法读取候选岗位')
        const json = await res.json()
        if (!json?.success || !Array.isArray(json.items)) throw new Error('候选数据格式错误')
        return json.items
      }
      const items = await read('size=60')
      if (cid && /^\d+$/.test(cid) && !items.some(item => String(item.id) === cid)) {
        const exact = await read(`candidateId=${cid}&size=1`)
        if (String(exact[0]?.id) === cid) items.unshift(exact[0])
      }
      if (signal?.aborted) return
      setCandidates(items)
      if (cid) {
        const found = items.find(item => String(item.id) === cid)
        if (!found) {
          setSelectedCandidateId('')
          showNotice('目标岗位已不存在，请重新选择或粘贴招聘原文。', true)
        } else if (refreshId === undefined) applyCandidate(found)
      }
    } catch {
      if (!signal?.aborted) showNotice('未能载入候选岗位，可刷新或手动粘贴 JD。', true)
    } finally {
      if (!signal?.aborted) setLoadingCandidates(false)
    }
  }, [applyCandidate, showNotice])

  useEffect(() => {
    const controller = new AbortController()
    void loadCandidates(undefined, controller.signal)
    return () => controller.abort()
  }, [loadCandidates])

  const selected = candidates.find(item => String(item.id) === selectedCandidateId)
  const locked = loadingCandidates || tailorBusy || replyBusy || questionBusy || evalBusy

  const copyText = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text)
      showNotice('已复制到剪贴板。')
    } catch {
      showNotice('复制失败，请手动选中复制。', true)
    }
  }

  const handleTailorResume = async () => {
    setTailorBusy(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/copilot/tailor-resume`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          candidateId: selectedCandidateId ? Number(selectedCandidateId) : null,
          company,
          jobTitle,
          jdText,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        setTailorData(json.data)
        showNotice('已生成零编造定向改简历建议，请逐条核对指标真实性。')
      } else {
        showNotice(json?.message || '生成定向改简历失败', true)
      }
    } catch {
      showNotice('请求失败，请确认本机服务与 AI 供应商已连通。', true)
    } finally {
      setTailorBusy(false)
    }
  }

  const handleDraftHrReply = async () => {
    if (!hrMessage.trim()) {
      showNotice('请先粘贴 HR 发来的消息内容。', true)
      return
    }
    setReplyBusy(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/copilot/hr-reply`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          candidateId: selectedCandidateId ? Number(selectedCandidateId) : null,
          company,
          jobTitle,
          jdText,
          hrMessage,
          intent: hrIntent,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        setReplyData(json.data)
        showNotice('已起草 3 种高情商回复方案，可直接一键复制。')
      } else {
        showNotice(json?.message || '起草回复失败', true)
      }
    } catch {
      showNotice('请求失败，请检查 AI 供应商连接。', true)
    } finally {
      setReplyBusy(false)
    }
  }

  const handleGenerateQuestions = async () => {
    setQuestionBusy(true)
    setNotice(null)
    setEvalResult(null)
    try {
      const res = await fetch(`${API_BASE}/api/copilot/mock-interview/questions`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          candidateId: selectedCandidateId ? Number(selectedCandidateId) : null,
          company,
          jobTitle,
          jdText,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data?.questions) {
        setQuestions(json.data.questions)
        setActiveQuestionIdx(0)
        setUserAnswer('')
        showNotice(`已针对「${jobTitle || '目标岗位'}」生成 ${json.data.questions.length} 道高概率追问题。`)
      } else {
        showNotice(json?.message || '生成面试题失败', true)
      }
    } catch {
      showNotice('出题请求失败，请检查 AI 配置。', true)
    } finally {
      setQuestionBusy(false)
    }
  }

  const handleEvaluateAnswer = async () => {
    const activeQ = questions[activeQuestionIdx]
    if (!activeQ || !userAnswer.trim()) {
      showNotice('请先选择一道题目并输入你的模拟回答。', true)
      return
    }
    setEvalBusy(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/copilot/mock-interview/evaluate`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          candidateId: selectedCandidateId ? Number(selectedCandidateId) : null,
          company,
          jobTitle,
          question: activeQ.question,
          answer: userAnswer,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        setEvalResult(json.data)
        showNotice('已完成 STAR 维度打分与示范话术优化。')
      } else {
        showNotice(json?.message || '点评回答失败', true)
      }
    } catch {
      showNotice('点评请求失败，请检查 AI 配置。', true)
    } finally {
      setEvalBusy(false)
    }
  }

  const activeQuestion = questions[activeQuestionIdx]

  return (
    <div className="mx-auto max-w-6xl space-y-5 p-4 md:p-6">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="flex items-center gap-2 text-2xl font-bold tracking-tight">
            <Sparkles className="h-6 w-6 text-primary" />
            AI 求职助理工作台
          </h1>
          <p className="mt-1 text-sm text-muted-foreground">
            结合你的真实核对简历与目标岗位 JD，提供单岗零编造改简历、HR 高情商 3 风格回复与 STAR 模拟面试陪练。
          </p>
        </div>
        <div className="flex items-center gap-2">
          <Link
            href="/candidates"
            prefetch={false}
            className="inline-flex h-9 items-center gap-1.5 rounded-md border px-3 text-xs font-medium hover:bg-muted"
          >
            <ArrowLeft className="h-3.5 w-3.5" />
            返回候选总池
          </Link>
          <Button type="button" variant="ghost" size="icon" disabled={locked} onClick={() => void loadCandidates(selectedCandidateId)} title="刷新候选列表">
            <RefreshCw className="h-4 w-4" />
          </Button>
        </div>
      </div>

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

      {/* 目标岗位上下文卡 */}
      <Card>
        <CardHeader className="pb-3">
          <CardTitle className="text-sm">目标岗位上下文（从候选总池秒选，或直接粘贴任意 JD）</CardTitle>
          {selected && <p className="text-xs text-muted-foreground">来源：{jdLabel(selected)}。请核实并补充原文，再生成建议。</p>}
          <CardDescription className="text-xs">
            所有 AI 能力均自动读取你在「简历导入与核对」中绑定的真实简历，并遵循零编造护栏。
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-3">
          <div className="grid gap-3 md:grid-cols-3">
            <div className="space-y-1">
              <label htmlFor="assistant-candidate" className="text-xs font-medium text-muted-foreground">快速带入候选总池岗位</label>
              <select
                id="assistant-candidate"
                disabled={locked}
                value={selectedCandidateId}
                onChange={(e) => {
                  const val = e.target.value
                  setSelectedCandidateId(val)
                  const found = candidates.find((c) => String(c.id) === val)
                  if (found) applyCandidate(found)
                }}
                className="h-9 w-full rounded-md border bg-background px-2.5 text-xs"
              >
                <option value="">— 手动输入目标岗位 / JD —</option>
                {candidates.map((c) => (
                  <option key={c.id} value={String(c.id)}>
                    [{scoreLabel(c)}] {c.companyName} · {c.jobName} {c.salary ? `(${c.salary})` : ''}
                  </option>
                ))}
              </select>
            </div>
            <div className="space-y-1">
              <label htmlFor="assistant-company" className="text-xs font-medium text-muted-foreground">目标公司</label>
              <Input id="assistant-company" disabled={locked} value={company} onChange={(e) => setCompany(e.target.value)} placeholder="如：某互联网科技公司" className="h-9 text-xs" />
            </div>
            <div className="space-y-1">
              <label htmlFor="assistant-title" className="text-xs font-medium text-muted-foreground">目标岗位</label>
              <Input id="assistant-title" disabled={locked} value={jobTitle} onChange={(e) => setJobTitle(e.target.value)} placeholder="如：后端 / AI 应用开发工程师" className="h-9 text-xs" />
            </div>
          </div>
          <div className="space-y-1">
            <label htmlFor="assistant-jd" className="text-xs font-medium text-muted-foreground">目标岗位 JD 描述（粘贴越完整，改简历与面试出题越精准）</label>
            <Textarea
              rows={3}
              id="assistant-jd"
              disabled={locked}
              value={jdText}
              onChange={(e) => setJdText(e.target.value)}
              placeholder="粘贴职位职责、任职要求、加分项等…"
              className="text-xs leading-relaxed"
            />
          </div>
        </CardContent>
      </Card>

      {/* 三大实战模式切换 */}
      <div className="flex flex-wrap gap-2">
        {[
          { id: 'tailor' as AssistantTab, label: '单岗定向改简历', icon: FileEdit, desc: '零编造重排要点与 ATS 关键词' },
          { id: 'reply' as AssistantTab, label: 'HR 高情商回复器', icon: MessageSquareQuote, desc: '3 种风格一键复制回复' },
          { id: 'interview' as AssistantTab, label: 'AI 模拟面试官', icon: Mic, desc: '针对性出题 + STAR 评分' },
        ].map((item) => {
          const Icon = item.icon
          const active = tab === item.id
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => setTab(item.id)}
              className={`flex items-center gap-2.5 rounded-xl border px-4 py-2.5 text-left transition ${
                active
                  ? 'border-primary bg-primary text-primary-foreground shadow-sm'
                  : 'border-border bg-card text-foreground hover:bg-muted/60'
              }`}
            >
              <Icon className="h-4 w-4 shrink-0" />
              <div>
                <div className="text-xs font-semibold">{item.label}</div>
                <div className={`text-[11px] ${active ? 'text-primary-foreground/80' : 'text-muted-foreground'}`}>{item.desc}</div>
              </div>
            </button>
          )
        })}
      </div>

      {/* 模式 1：单岗定向改简历 */}
      {tab === 'tailor' && (
        <Card>
          <CardHeader className="flex flex-row flex-wrap items-center justify-between gap-3">
            <div>
              <CardTitle className="text-base">单岗定向改简历（严格零编造护栏）</CardTitle>
              <CardDescription className="text-xs">
                仅重排与对齐你真实简历中的经历重点，不编造任何经历或数据指标。
              </CardDescription>
            </div>
            <Button type="button" disabled={tailorBusy} onClick={() => void handleTailorResume()}>
              {tailorBusy ? <Loader2 className="mr-1.5 h-4 w-4 animate-spin" /> : <Sparkles className="mr-1.5 h-4 w-4" />}
              {tailorBusy ? 'AI 分析生成中…' : '生成定向简历优化建议'}
            </Button>
          </CardHeader>
          <CardContent className="space-y-4">
            {!tailorData ? (
              <div className="rounded-lg border border-dashed py-10 text-center text-xs text-muted-foreground">
                选择上方候选岗位或粘贴 JD 后，点击右上角「生成定向简历优化建议」。
              </div>
            ) : (
              <div className="space-y-4 text-xs">
                <div className="flex items-start gap-2 rounded-lg border border-teal-200 bg-teal-50/70 p-3 text-teal-900 dark:border-teal-900 dark:bg-teal-950/40 dark:text-teal-200">
                  <ShieldCheck className="mt-0.5 h-4 w-4 shrink-0" />
                  <div>
                    <span className="font-semibold">零编造核对提醒（匹配简历版本：{tailorData.resumeLabel || '当前绑定简历'}）：</span>
                    {tailorData.cautionNote}
                  </div>
                </div>

                {((tailorData.benefitTags?.length ?? 0) > 0 || (tailorData.redFlagTags?.length ?? 0) > 0) && (
                  <div className="flex flex-wrap items-center gap-1.5">
                    {(tailorData.benefitTags || []).map((b) => (
                      <span key={b} className="rounded-full bg-emerald-100 px-2.5 py-0.5 text-[11px] font-medium text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300">
                        福利：{b}
                      </span>
                    ))}
                    {(tailorData.redFlagTags || []).map((r) => (
                      <span key={r} className="rounded-full bg-rose-100 px-2.5 py-0.5 text-[11px] font-medium text-rose-800 dark:bg-rose-950/60 dark:text-rose-300">
                        风险：{r}
                      </span>
                    ))}
                  </div>
                )}

                <div className="grid gap-4 md:grid-cols-2">
                  <div className="rounded-lg border p-3.5">
                    <div className="font-semibold text-emerald-700 dark:text-emerald-400">核心契合亮点（真实经历背书）</div>
                    <ul className="mt-2 list-disc space-y-1.5 pl-4 text-muted-foreground">
                      {Array.from(new Set(tailorData.matchedHighlights)).map((h) => (
                        <li key={h}>{h}</li>
                      ))}
                    </ul>
                  </div>
                  <div className="rounded-lg border p-3.5">
                    <div className="font-semibold text-amber-700 dark:text-amber-400">诚实能力差距与应对</div>
                    <ul className="mt-2 list-disc space-y-1.5 pl-4 text-muted-foreground">
                      {Array.from(new Set(tailorData.honestGaps)).map((g) => (
                        <li key={g}>{g}</li>
                      ))}
                    </ul>
                  </div>
                </div>

                <div className="space-y-2.5">
                  <div className="font-semibold text-foreground">建议重写后的简历要点（可直接复制微调）</div>
                  {tailorData.tailoredBullets.map((b) => (
                    <div key={JSON.stringify(b)} className="rounded-lg border bg-muted/30 p-3.5">
                      <div className="flex items-center justify-between gap-2">
                        <span className="font-semibold text-primary">{b.section}</span>
                        <Button type="button" size="sm" variant="ghost" onClick={() => void copyText(b.rewritten)}>
                          <Copy className="mr-1 h-3.5 w-3.5" /> 复制
                        </Button>
                      </div>
                      {b.beforeHint && <div className="mt-1 text-[11px] text-muted-foreground">原侧重点：{b.beforeHint}</div>}
                      <p className="mt-1.5 leading-relaxed text-foreground">{b.rewritten}</p>
                    </div>
                  ))}
                </div>

                {tailorData.atsKeywords.length > 0 && (
                  <div className="rounded-lg border p-3.5">
                    <div className="font-semibold text-foreground">建议自然呼应的 JD 核心关键词（ATS 筛选友好）</div>
                    <div className="mt-2 flex flex-wrap gap-1.5">
                      {tailorData.atsKeywords.map((kw) => (
                        <span key={kw} className="rounded-md border bg-primary/5 px-2 py-0.5 text-[11px] font-medium text-primary">
                          {kw}
                        </span>
                      ))}
                    </div>
                  </div>
                )}
              </div>
            )}
          </CardContent>
        </Card>
      )}

      {/* 模式 2：HR 高情商回复起草器 */}
      {tab === 'reply' && (
        <Card>
          <CardHeader>
            <CardTitle className="text-base">HR 高情商 3 风格回复起草器</CardTitle>
            <CardDescription className="text-xs">
              粘贴 HR 发来的消息（约面、问离职、压薪资、追问技术栈），一键生成 3 种风格话术。
            </CardDescription>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="flex flex-wrap items-center gap-1.5">
              <span className="text-xs text-muted-foreground">常见场景速填：</span>
              {HR_PRESETS.map((p) => (
                <button
                  key={p.label}
                  type="button"
                  onClick={() => setHrMessage(p.text)}
                  className="rounded-full border px-2.5 py-1 text-[11px] text-muted-foreground hover:border-primary hover:text-primary"
                >
                  {p.label}
                </button>
              ))}
            </div>
            <div className="space-y-2">
              <label htmlFor="assistant-hr" className="text-xs font-medium">HR / 面试官发来的原话</label>
              <Textarea
                rows={3}
                id="assistant-hr"
                value={hrMessage}
                onChange={(e) => setHrMessage(e.target.value)}
                placeholder="例如：您好，看了您的简历很感兴趣，方便聊聊目前薪资和期望薪资吗？"
                className="text-xs"
              />
            </div>
            <div className="flex flex-wrap items-center gap-3">
              <Input
                value={hrIntent}
                onChange={(e) => setHrIntent(e.target.value)}
                placeholder="补充诉求（可选）：如期望不低于 25K / 最快两周到岗 / 想先了解业务方向"
                className="h-9 max-w-md text-xs"
              />
              <Button type="button" disabled={replyBusy} onClick={() => void handleDraftHrReply()}>
                {replyBusy ? <Loader2 className="mr-1.5 h-4 w-4 animate-spin" /> : <MessageSquareQuote className="mr-1.5 h-4 w-4" />}
                {replyBusy ? '生成 3 风格回复中…' : '一键起草 3 风格回复'}
              </Button>
            </div>

            {replyData && replyData.replies.length > 0 && (
              <div className="grid gap-3 pt-2 md:grid-cols-3">
                {replyData.replies.map((r) => (
                  <div key={JSON.stringify(r)} className="flex flex-col justify-between rounded-xl border bg-muted/25 p-4 text-xs">
                    <div className="space-y-2">
                      <div className="flex items-center justify-between gap-2">
                        <span className="font-semibold text-foreground">{r.style}</span>
                        <span className="rounded-full bg-primary/10 px-2 py-0.5 text-[10px] font-medium text-primary">{r.tag}</span>
                      </div>
                      <p className="leading-relaxed text-foreground">{r.content}</p>
                      {r.tip && <p className="text-[11px] text-muted-foreground">提示：{r.tip}</p>}
                    </div>
                    <Button type="button" size="sm" variant="outline" className="mt-3 w-full" onClick={() => void copyText(r.content)}>
                      <Copy className="mr-1.5 h-3.5 w-3.5" /> 复制该版本
                    </Button>
                  </div>
                ))}
              </div>
            )}
          </CardContent>
        </Card>
      )}

      {/* 模式 3：AI 模拟面试官 */}
      {tab === 'interview' && (
        <Card>
          <CardHeader className="flex flex-row flex-wrap items-center justify-between gap-3">
            <div>
              <CardTitle className="text-base">AI 模拟面试官（针对 JD 与简历薄弱点追问 + STAR 评分）</CardTitle>
              <CardDescription className="text-xs">
                先生成 5 道高概率面试追问题，逐题作答后获得 STAR 结构体检与示范优化回答。
              </CardDescription>
            </div>
            <Button type="button" disabled={questionBusy} onClick={() => void handleGenerateQuestions()}>
              {questionBusy ? <Loader2 className="mr-1.5 h-4 w-4 animate-spin" /> : <Mic className="mr-1.5 h-4 w-4" />}
              {questionBusy ? '面试官出题中…' : questions.length > 0 ? '重新生成 5 道题' : '生成 5 道针对性面试题'}
            </Button>
          </CardHeader>
          <CardContent className="space-y-4">
            {questions.length === 0 ? (
              <div className="rounded-lg border border-dashed py-10 text-center text-xs text-muted-foreground">
                选择上方候选岗位或粘贴 JD 后，点击「生成 5 道针对性面试题」开始实战演练。
              </div>
            ) : (
              <div className="grid gap-4 lg:grid-cols-12">
                <div className="space-y-2 lg:col-span-5">
                  {questions.map((q, idx) => {
                    const selected = idx === activeQuestionIdx
                    return (
                      <button
                        key={q.id ?? idx}
                        type="button"
                        onClick={() => { setActiveQuestionIdx(idx); setEvalResult(null) }}
                        className={`w-full rounded-lg border p-3 text-left text-xs transition ${
                          selected
                            ? 'border-primary bg-primary/5 ring-1 ring-primary/30'
                            : 'border-border hover:bg-muted/50'
                        }`}
                      >
                        <div className="flex items-center justify-between gap-2">
                          <span className="font-semibold text-primary">Q{idx + 1} · {q.category}</span>
                        </div>
                        <p className="mt-1 line-clamp-2 font-medium text-foreground">{q.question}</p>
                        <p className="mt-1 text-[11px] text-muted-foreground">考察意图：{q.intent}</p>
                      </button>
                    )
                  })}
                </div>

                <div className="space-y-3 lg:col-span-7">
                  {activeQuestion && (
                    <div className="rounded-lg border bg-muted/30 p-4 text-xs">
                      <div className="font-semibold text-primary">当前题目（{activeQuestion.category}）</div>
                      <p className="mt-1.5 text-sm font-semibold text-foreground">{activeQuestion.question}</p>
                      <p className="mt-1 text-muted-foreground">考察意图：{activeQuestion.intent}</p>
                      {activeQuestion.keyPoints.length > 0 && (
                        <div className="mt-2 flex flex-wrap gap-1.5">
                          {Array.from(new Set(activeQuestion.keyPoints)).map((kp) => (
                            <span key={kp} className="rounded bg-background px-2 py-0.5 text-[11px] text-muted-foreground border">
                              要点：{kp}
                            </span>
                          ))}
                        </div>
                      )}
                    </div>
                  )}

                  <Textarea
                    rows={5}
                    value={userAnswer}
                    onChange={(e) => setUserAnswer(e.target.value)}
                    placeholder="按 STAR 结构（背景 Situation -> 任务 Task -> 你的核心行动 Action -> 量化结果 Result）写下你的模拟回答…"
                    className="text-xs leading-relaxed"
                  />

                  <div className="flex justify-end">
                    <Button type="button" disabled={evalBusy || !userAnswer.trim()} onClick={() => void handleEvaluateAnswer()}>
                      {evalBusy ? <Loader2 className="mr-1.5 h-4 w-4 animate-spin" /> : <CheckCircle2 className="mr-1.5 h-4 w-4" />}
                      {evalBusy ? '面试官评分中…' : '提交回答并 STAR 评分'}
                    </Button>
                  </div>

                  {evalResult && (
                    <div className="space-y-3 rounded-xl border bg-card p-4 text-xs">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div className="flex items-center gap-2">
                          <span className="rounded-md bg-primary px-2.5 py-1 text-sm font-bold text-primary-foreground">
                            {evalResult.score} 分 · {evalResult.level}
                          </span>
                        </div>
                        <div className="flex flex-wrap gap-1.5">
                          {([
                            ['S 情境', evalResult.starCheck.situation],
                            ['T 任务', evalResult.starCheck.task],
                            ['A 行动', evalResult.starCheck.action],
                            ['R 结果', evalResult.starCheck.result],
                          ] as Array<[string, boolean]>).map(([label, ok]) => (
                            <span
                              key={label}
                              className={`inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[11px] font-medium ${
                                ok
                                  ? 'bg-emerald-100 text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300'
                                  : 'bg-amber-100 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300'
                              }`}
                            >
                              {ok ? <CheckCircle2 className="h-3 w-3" /> : <AlertTriangle className="h-3 w-3" />}
                              {label}
                            </span>
                          ))}
                        </div>
                      </div>

                      <div className="grid gap-3 md:grid-cols-2">
                        <div className="rounded-md border bg-emerald-50/50 p-2.5 dark:bg-emerald-950/20">
                          <div className="font-semibold text-emerald-700 dark:text-emerald-400">回答亮点</div>
                          <ul className="mt-1 list-disc space-y-1 pl-4 text-muted-foreground">
                            {Array.from(new Set(evalResult.strengths)).map((s) => <li key={s}>{s}</li>)}
                          </ul>
                        </div>
                        <div className="rounded-md border bg-amber-50/50 p-2.5 dark:bg-amber-950/20">
                          <div className="font-semibold text-amber-700 dark:text-amber-400">扣分风险与改进建议</div>
                          <ul className="mt-1 list-disc space-y-1 pl-4 text-muted-foreground">
                            {Array.from(new Set(evalResult.weaknesses)).map((w) => <li key={w}>{w}</li>)}
                          </ul>
                        </div>
                      </div>

                      {evalResult.improvedAnswer && (
                        <div className="rounded-md border bg-muted/30 p-3">
                          <div className="flex items-center justify-between">
                            <span className="font-semibold text-foreground">示范优化话术</span>
                            <Button type="button" size="sm" variant="ghost" onClick={() => void copyText(evalResult.improvedAnswer)}>
                              <Copy className="mr-1 h-3.5 w-3.5" /> 复制
                            </Button>
                          </div>
                          <p className="mt-1.5 whitespace-pre-line leading-relaxed text-foreground">{evalResult.improvedAnswer}</p>
                        </div>
                      )}
                    </div>
                  )}
                </div>
              </div>
            )}
          </CardContent>
        </Card>
      )}
    </div>
  )
}
