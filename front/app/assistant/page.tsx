'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import Link from 'next/link'
import {
  AlertTriangle,
  ArrowLeft,
  BookmarkPlus,
  CheckCircle2,
  Copy,
  Download,
  FileEdit,
  Loader2,
  MessageSquareQuote,
  Mic,
  Printer,
  RefreshCw,
  ShieldCheck,
  Sparkles,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Textarea } from '@/components/ui/textarea'
import PageHeader from '@/app/components/PageHeader'
import { API_BASE } from '@/lib/api'
import { jdLabel, scoreLabel, type CandidateItem as CandidateOption } from '@/lib/candidate-pool'
import { LIMITS, RESUME_SECTION_LIMITS, type Resume } from '@/lib/workspace'
import { commitWorkspace } from '@/lib/workspace-store'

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
  starCheck: Partial<Record<'situation' | 'task' | 'action' | 'result', boolean>>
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

  const pending = useRef<AbortController | null>(null)
  const [busy, setBusy] = useState<AssistantTab | 'evaluate' | null>(null)
  const tailorBusy = busy === 'tailor'
  const replyBusy = busy === 'reply'
  const questionBusy = busy === 'interview'
  const evalBusy = busy === 'evaluate'

  // 模式 1：定向改简历
  const [tailorData, setTailorData] = useState<TailorResult | null>(null)
  const [selectedBulletIdxs, setSelectedBulletIdxs] = useState<number[]>([])
  const [editedBullets, setEditedBullets] = useState<Record<number, string>>({})
  const [editingBulletIdx, setEditingBulletIdx] = useState<number | null>(null)
  const [printPreviewOpen, setPrintPreviewOpen] = useState(false)

  // 模式 2：HR 回复起草器
  const [hrMessage, setHrMessage] = useState('')
  const [hrIntent, setHrIntent] = useState('')
  const [replyData, setReplyData] = useState<HrReplyResult | null>(null)

  // 模式 3：模拟面试官
  const [questions, setQuestions] = useState<InterviewQuestion[]>([])
  const [activeQuestionIdx, setActiveQuestionIdx] = useState<number>(0)
  const [answers, setAnswers] = useState<Record<number, string>>({})
  const userAnswer = answers[activeQuestionIdx] ?? ''
  const [evalResult, setEvalResult] = useState<EvaluationResult | null>(null)

  const showNotice = useCallback((text: string, isError = false) => {
    setNotice({ text, isError })
  }, [])

  const cancelPending = useCallback(() => {
    pending.current?.abort()
    pending.current = null
    setBusy(null)
    setNotice(null)
  }, [])

  const resetTarget = useCallback(() => {
    cancelPending()
    setSelectedCandidateId('')
    setTailorData(null)
    setSelectedBulletIdxs([])
    setEditedBullets({})
    setEditingBulletIdx(null)
    setPrintPreviewOpen(false)
    setReplyData(null)
    setQuestions([])
    setActiveQuestionIdx(0)
    setAnswers({})
    setEvalResult(null)
  }, [cancelPending])

  const applyCandidate = useCallback((item?: CandidateOption) => {
    resetTarget()
    setSelectedCandidateId(item ? String(item.id) : '')
    setCompany(item?.companyName || '')
    setJobTitle(item?.jobName || '')
    setJdText(item?.jdSummary || '')
    setHrMessage('')
    setHrIntent('')
  }, [resetTarget])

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
          resetTarget()
          showNotice('目标岗位已不存在，请重新选择或粘贴招聘原文。', true)
        } else if (refreshId === undefined) applyCandidate(found)
      }
    } catch {
      if (!signal?.aborted) showNotice('未能载入候选岗位，可刷新或手动粘贴 JD。', true)
    } finally {
      if (!signal?.aborted) setLoadingCandidates(false)
    }
  }, [applyCandidate, resetTarget, showNotice])

  useEffect(() => {
    const controller = new AbortController()
    void loadCandidates(undefined, controller.signal)
    return () => {
      controller.abort()
      pending.current?.abort()
    }
  }, [loadCandidates])

  const selected = candidates.find(item => String(item.id) === selectedCandidateId)
  const locked = loadingCandidates

  const copyText = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text)
      showNotice('已复制到剪贴板。')
    } catch {
      showNotice('复制失败，请手动选中复制。', true)
    }
  }

  const request = async <T,>(mode: NonNullable<typeof busy>, path: string, fields: Record<string, string>,
    failure: string, accept: (data: T) => boolean) => {
    cancelPending()
    const controller = new AbortController()
    pending.current = controller
    setBusy(mode)
    try {
      const res = await fetch(`${API_BASE}/api/copilot/${path}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        signal: controller.signal,
        body: JSON.stringify({
          candidateId: selectedCandidateId ? Number(selectedCandidateId) : null, company, jobTitle, ...fields,
        }),
      })
      const json = await res.json()
      if (controller.signal.aborted) return
      if (!res.ok || json?.success !== true) {
        showNotice(typeof json?.message === 'string' ? json.message : failure, true)
      } else if (!json.data || !accept(json.data)) {
        showNotice(`${failure}，模型没有返回有效结果。`, true)
      }
    } catch {
      if (!controller.signal.aborted) showNotice(`${failure}，请检查本机服务和模型配置。`, true)
    } finally {
      if (pending.current === controller) {
        pending.current = null
        setBusy(null)
      }
    }
  }

  const handleTailorResume = () => {
    setTailorData(null)
    setSelectedBulletIdxs([])
    setEditedBullets({})
    setEditingBulletIdx(null)
    setPrintPreviewOpen(false)
    return request<TailorResult>('tailor', 'tailor-resume', { jdText }, '生成定向改简历失败', data => {
      const sections = [data.matchedHighlights, data.tailoredBullets, data.honestGaps, data.atsKeywords]
      if (!sections.every(Array.isArray) || !sections.some(section => section.length)) return false
      setTailorData(data)
      setSelectedBulletIdxs(data.tailoredBullets.map((_, idx) => idx))
      showNotice('已生成简历建议，请逐条核实经历和指标，勾选后可导出单岗定制 PDF 或保存为工作台副本。')
      return true
    })
  }

  const toggleBullet = (idx: number) => {
    setSelectedBulletIdxs(prev => (prev.includes(idx) ? prev.filter(i => i !== idx) : [...prev, idx].sort((a, b) => a - b)))
  }

  const resolvedBulletText = (idx: number, fallback: string) => (editedBullets[idx] ?? fallback).trim()

  const buildTailoredResumeDoc = () => {
    if (!tailorData) return null
    const targetCompany = (company || tailorData.targetCompany || '目标公司').trim()
    const targetRole = (jobTitle || tailorData.targetTitle || '目标岗位').trim()
    const baseLabel = (tailorData.resumeLabel || '当前绑定简历').trim()
    const chosenBullets = tailorData.tailoredBullets
      .map((b, idx) => ({ idx, section: b.section, text: resolvedBulletText(idx, b.rewritten) }))
      .filter(item => selectedBulletIdxs.includes(item.idx) && item.text.length > 0)
    const uniqueHighlights = Array.from(new Set(tailorData.matchedHighlights.map(s => s.trim()).filter(Boolean)))
    const uniqueKeywords = Array.from(new Set(tailorData.atsKeywords.map(s => s.trim()).filter(Boolean)))
    const hasPlaceholder = chosenBullets.some(b => /【请补充|请核实|待补充/.test(b.text))
    const evidenceLines = chosenBullets.map(b => `[${b.section}] ${b.text}`).join('\n\n')
    const summaryText = uniqueHighlights.map(h => `• ${h}`).join('\n')
    const skillsText = uniqueKeywords.join('、')
    const plainText = [
      `${targetCompany} · ${targetRole}（定向简历摘要）`,
      `基准简历：${baseLabel}`,
      '',
      uniqueHighlights.length ? `【核心契合亮点】\n${summaryText}` : '',
      uniqueKeywords.length ? `【核心关键词】\n${skillsText}` : '',
      chosenBullets.length ? `【定向优化经历要点】\n${evidenceLines}` : '',
    ].filter(Boolean).join('\n\n')
    return {
      targetCompany,
      targetRole,
      baseLabel,
      chosenBullets,
      uniqueHighlights,
      uniqueKeywords,
      hasPlaceholder,
      summaryText,
      skillsText,
      evidenceLines,
      plainText,
    }
  }

  const handleDownloadTailoredTxt = () => {
    const doc = buildTailoredResumeDoc()
    if (!doc) return
    try {
      const blob = new Blob([doc.plainText], { type: 'text/plain;charset=utf-8' })
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url
      const safeName = `${doc.targetCompany}-${doc.targetRole}-定制简历.txt`.replace(/[\\/:*?"<>|]/g, '_')
      a.download = safeName
      a.click()
      URL.revokeObjectURL(url)
      showNotice('已下载定向简历纯文本。')
    } catch {
      showNotice('下载失败，请尝试复制正文。', true)
    }
  }

  const handleSaveTailoredToWorkspace = () => {
    const doc = buildTailoredResumeDoc()
    if (!doc) return
    if (doc.chosenBullets.length === 0 && doc.uniqueHighlights.length === 0) {
      showNotice('请至少勾选一条改写要点后再保存到工作台。', true)
      return
    }
    try {
      let savedName = ''
      commitWorkspace(before => {
        if (before.resumes.length >= LIMITS.resumes) {
          throw new Error(`工作台简历已达上限（${LIMITS.resumes} 份），请先在「简历材料」整理后再保存。`)
        }
        const rawBase = `${doc.targetCompany}·${doc.targetRole}定制版`.replace(/\s+/g, '')
        let candidate = rawBase.slice(0, 64)
        let seq = 2
        while (before.resumes.some(r => r.name === candidate)) {
          const suffix = `(${seq++})`
          candidate = rawBase.slice(0, 64 - suffix.length) + suffix
        }
        savedName = candidate
        const nextResume: Resume = {
          id: globalThis.crypto.randomUUID(),
          name: candidate,
          target: `${doc.targetCompany} · ${doc.targetRole}`.slice(0, 120),
          summary: doc.summaryText.slice(0, 1200),
          skills: doc.skillsText.slice(0, 400),
          evidence: doc.evidenceLines.slice(0, RESUME_SECTION_LIMITS.evidence),
        }
        return { ...before, resumes: [nextResume, ...before.resumes] }
      })
      showNotice(`已保存为工作台简历副本「${savedName}」，可在首页「简历材料」中关联目标岗位或打印 PDF。`)
    } catch (e) {
      showNotice(e instanceof Error ? e.message : '保存工作台副本失败。', true)
    }
  }

  const editReply = (message: string, intent: string) => {
    cancelPending()
    setHrMessage(message)
    setHrIntent(intent)
    setReplyData(null)
  }

  const handleDraftHrReply = () => {
    if (!hrMessage.trim()) {
      showNotice('请先粘贴 HR 发来的消息内容。', true)
      return
    }
    setReplyData(null)
    return request<HrReplyResult>('reply', 'hr-reply', { jdText, hrMessage, intent: hrIntent }, '起草回复失败', data => {
      if (!Array.isArray(data.replies)) return false
      const replies = data.replies.filter(r => typeof r?.content === 'string' && r.content.trim())
      if (!replies.length) return false
      setReplyData({ replies })
      showNotice(`已起草 ${replies.length} 条回复，请核实后再使用。`)
      return true
    })
  }

  const handleGenerateQuestions = () => {
    setEvalResult(null)
    return request<{ questions: InterviewQuestion[] }>('interview', 'mock-interview/questions', { jdText }, '生成面试题失败', data => {
      if (!Array.isArray(data.questions)) return false
      const next = data.questions.filter(q => typeof q?.question === 'string' && q.question.trim() && Array.isArray(q.keyPoints))
      if (!next.length) return false
      setQuestions(next)
      setActiveQuestionIdx(0)
      setAnswers({})
      showNotice(`已针对「${jobTitle || '目标岗位'}」生成 ${next.length} 道面试题。`)
      return true
    })
  }

  const handleEvaluateAnswer = () => {
    const activeQ = questions[activeQuestionIdx]
    if (!activeQ || !userAnswer.trim()) {
      showNotice('请先选择一道题目并输入你的模拟回答。', true)
      return
    }
    setEvalResult(null)
    return request<EvaluationResult>('evaluate', 'mock-interview/evaluate',
      { question: activeQ.question, answer: userAnswer }, '点评回答失败', data => {
        if (!Number.isInteger(data.score) || data.score < 0 || data.score > 100 ||
          !Array.isArray(data.strengths) || !Array.isArray(data.weaknesses)) return false
        setEvalResult({ ...data, starCheck: data.starCheck ?? {} })
        showNotice('已收到本题点评。')
        return true
      })
  }

  const activeQuestion = questions[activeQuestionIdx]

  return (
    <div className="space-y-5">
      <PageHeader title="AI 求职助理工作台" icon={<Sparkles />} workspaceSection="个人求职 / AI 匹配与优化"
        subtitle="按目标岗位整理简历要点、起草 HR 回复，或逐题练习面试并查看 STAR 点评。"
        actions={<>
          <Button asChild variant="outline"><Link href="/candidates" prefetch={false}>
            <ArrowLeft aria-hidden="true" />返回候选总池
          </Link></Button>
          <Button type="button" variant="ghost" size="icon" disabled={locked} onClick={() => void loadCandidates(selectedCandidateId)} title="刷新候选列表" aria-label="刷新候选列表">
            <RefreshCw className="h-4 w-4" />
          </Button>
        </>} />

      {notice && (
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

      {/* 目标岗位上下文卡 */}
      <Card>
        <CardHeader className="pb-3">
          <CardTitle className="text-sm">目标岗位上下文（从候选总池秒选，或直接粘贴任意 JD）</CardTitle>
          {selected && <p className="text-xs text-muted-foreground">来源：{jdLabel(selected)}。请核实并补充原文，再生成建议。</p>}
          <CardDescription className="text-xs">
            生成建议时会使用已配置的模型。请先核对岗位和简历材料，回复与面试示例需自行确认。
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
                onChange={e => applyCandidate(candidates.find(c => String(c.id) === e.target.value))}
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
              <Input id="assistant-company" disabled={locked} value={company} onChange={e => { resetTarget(); setCompany(e.target.value) }} placeholder="如：某互联网科技公司" className="h-9 text-xs" />
            </div>
            <div className="space-y-1">
              <label htmlFor="assistant-title" className="text-xs font-medium text-muted-foreground">目标岗位</label>
              <Input id="assistant-title" disabled={locked} value={jobTitle} onChange={e => { resetTarget(); setJobTitle(e.target.value) }} placeholder="如：后端 / AI 应用开发工程师" className="h-9 text-xs" />
            </div>
          </div>
          <div className="space-y-1">
            <label htmlFor="assistant-jd" className="text-xs font-medium text-muted-foreground">目标岗位 JD 描述（粘贴越完整，改简历与面试出题越精准）</label>
            <Textarea
              rows={3}
              id="assistant-jd"
              disabled={locked}
              value={jdText}
              onChange={e => { resetTarget(); setJdText(e.target.value) }}
              placeholder="粘贴职位职责、任职要求、加分项等…"
              className="text-xs leading-relaxed"
            />
          </div>
        </CardContent>
      </Card>

      {/* 三大实战模式切换 */}
      <div className="flex flex-wrap gap-2">
        {[
          { id: 'tailor' as AssistantTab, label: '单岗定向改简历', icon: FileEdit, desc: '经历要点与 ATS 关键词' },
          { id: 'reply' as AssistantTab, label: 'HR 高情商回复器', icon: MessageSquareQuote, desc: '根据 HR 原话起草回复' },
          { id: 'interview' as AssistantTab, label: 'AI 模拟面试官', icon: Mic, desc: '针对性出题 + STAR 评分' },
        ].map((item) => {
          const Icon = item.icon
          const active = tab === item.id
          return (
            <button
              key={item.id}
              type="button"
              onClick={() => { if (!active) { cancelPending(); setTab(item.id) } }}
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
              <CardTitle className="text-base">单岗定向改简历</CardTitle>
              <CardDescription className="text-xs">
                从已有经历中选择与岗位相关的内容。使用前请核对职责、时间和数字。
              </CardDescription>
            </div>
            <Button type="button" disabled={locked || tailorBusy} onClick={() => void handleTailorResume()}>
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
                    <span className="font-semibold">核对提醒（匹配简历版本：{tailorData.resumeLabel || '当前绑定简历'}）：</span>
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
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div>
                      <div className="font-semibold text-foreground">AI 改写草稿 · 尚未核实（已勾选 {selectedBulletIdxs.length} / {tailorData.tailoredBullets.length} 条）</div>
                      <p className="text-xs text-muted-foreground">请逐句核对经历、数字和单位，可点击「修改/补指标」把占位符替换为你的真实数据，再导出定制 PDF 或存为工作台副本。</p>
                    </div>
                    <div className="flex flex-wrap items-center gap-2">
                      <Button type="button" size="sm" variant="outline" onClick={() => setPrintPreviewOpen(v => !v)}>
                        <Printer className="mr-1.5 h-3.5 w-3.5" />
                        {printPreviewOpen ? '收起定制 PDF 预览' : '预览并导出本岗定制 PDF'}
                      </Button>
                      <Button type="button" size="sm" variant="secondary" onClick={handleSaveTailoredToWorkspace}>
                        <BookmarkPlus className="mr-1.5 h-3.5 w-3.5" />
                        保存为工作台定制简历副本
                      </Button>
                    </div>
                  </div>
                  {(() => {
                    const doc = buildTailoredResumeDoc()
                    return doc?.hasPlaceholder ? (
                      <div className="flex items-start gap-2 rounded-lg border border-amber-300/80 bg-amber-50/80 px-3 py-2 text-[11px] text-amber-900 dark:border-amber-800/70 dark:bg-amber-950/35 dark:text-amber-200">
                        <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0" />
                        <span>已勾选的要点中仍包含「【请补充…】」等占位提示，建议先点击对应条目的「修改/补指标」填入真实可核实数据，再打印 PDF。</span>
                      </div>
                    ) : null
                  })()}
                  {tailorData.tailoredBullets.map((b, idx) => {
                    const checked = selectedBulletIdxs.includes(idx)
                    const currentText = resolvedBulletText(idx, b.rewritten)
                    const isEditing = editingBulletIdx === idx
                    return (
                      <div key={`${b.section}-${idx}`} className={`rounded-lg border p-3.5 transition-colors ${checked ? 'border-primary/30 bg-muted/30' : 'border-border/60 bg-muted/10 opacity-70'}`}>
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <label className="inline-flex cursor-pointer items-center gap-2">
                            <input
                              type="checkbox"
                              checked={checked}
                              onChange={() => toggleBullet(idx)}
                              className="h-3.5 w-3.5 accent-primary"
                            />
                            <span className="font-semibold text-primary">{b.section}</span>
                          </label>
                          <div className="flex items-center gap-1">
                            <Button type="button" size="sm" variant="ghost" onClick={() => setEditingBulletIdx(isEditing ? null : idx)}>
                              <FileEdit className="mr-1 h-3.5 w-3.5" /> {isEditing ? '完成修改' : '修改/补指标'}
                            </Button>
                            <Button type="button" size="sm" variant="ghost" onClick={() => void copyText(currentText)}>
                              <Copy className="mr-1 h-3.5 w-3.5" /> 复制
                            </Button>
                          </div>
                        </div>
                        {b.beforeHint && <div className="mt-1 text-[11px] text-muted-foreground">原侧重点：{b.beforeHint}</div>}
                        {isEditing ? (
                          <Textarea
                            rows={3}
                            value={editedBullets[idx] ?? b.rewritten}
                            onChange={e => setEditedBullets(prev => ({ ...prev, [idx]: e.target.value }))}
                            className="mt-2 text-xs leading-relaxed"
                          />
                        ) : (
                          <p className="mt-1.5 whitespace-pre-wrap leading-relaxed text-foreground">{currentText}</p>
                        )}
                      </div>
                    )
                  })}
                </div>

                {printPreviewOpen && (() => {
                  const doc = buildTailoredResumeDoc()
                  if (!doc) return null
                  return (
                    <div className="rounded-xl border border-primary/35 bg-card p-4 shadow-sm space-y-3">
                      <div className="flex flex-wrap items-center justify-between gap-2 border-b pb-2.5">
                        <div>
                          <div className="text-sm font-semibold text-foreground">单岗定制简历 A4 打印预览</div>
                          <p className="text-[11px] text-muted-foreground">单栏极简 ATS 友好排版；点击「打印 / 另存 A4 PDF」时页面会自动隐藏导航栏，只输出下方简历正文。</p>
                        </div>
                        <div className="flex flex-wrap items-center gap-2">
                          <Button type="button" size="sm" variant="outline" onClick={handleDownloadTailoredTxt}>
                            <Download className="mr-1.5 h-3.5 w-3.5" /> 下载纯文本 (.txt)
                          </Button>
                          <Button type="button" size="sm" onClick={() => window.print()}>
                            <Printer className="mr-1.5 h-3.5 w-3.5" /> 打印 / 另存 A4 PDF
                          </Button>
                        </div>
                      </div>
                      <div className="rounded-lg border bg-background p-4 space-y-3 text-xs leading-relaxed">
                        <div>
                          <h3 className="text-base font-bold text-foreground">{doc.targetCompany} · {doc.targetRole}</h3>
                          <p className="text-[11px] text-muted-foreground">基于已核对版本：{doc.baseLabel}</p>
                        </div>
                        {doc.uniqueHighlights.length > 0 && (
                          <section>
                            <div className="font-semibold text-foreground mb-1">核心契合亮点</div>
                            <p className="whitespace-pre-wrap text-muted-foreground">{doc.summaryText}</p>
                          </section>
                        )}
                        {doc.uniqueKeywords.length > 0 && (
                          <section>
                            <div className="font-semibold text-foreground mb-1">核心技能与关键词</div>
                            <p className="text-muted-foreground">{doc.skillsText}</p>
                          </section>
                        )}
                        {doc.chosenBullets.length > 0 && (
                          <section>
                            <div className="font-semibold text-foreground mb-1">定向优化项目经历</div>
                            <p className="whitespace-pre-wrap text-foreground">{doc.evidenceLines}</p>
                          </section>
                        )}
                      </div>
                      {typeof document !== 'undefined' && createPortal(
                        <article className="ws-resume-print" aria-hidden="true">
                          <h1>{doc.targetCompany} · {doc.targetRole}</h1>
                          <p>定向简历摘要（基准版本：{doc.baseLabel}）</p>
                          {doc.summaryText && <section><h2>核心契合亮点</h2><p>{doc.summaryText}</p></section>}
                          {doc.skillsText && <section><h2>核心技能与关键词</h2><p>{doc.skillsText}</p></section>}
                          {doc.evidenceLines && <section><h2>定向优化项目经历</h2><p>{doc.evidenceLines}</p></section>}
                        </article>,
                        document.body,
                      )}
                    </div>
                  )
                })()}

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
            <CardTitle className="text-base">HR 回复草稿</CardTitle>
            <CardDescription className="text-xs">
              粘贴 HR 发来的消息（约面、问离职、压薪资、追问技术栈），按你的诉求起草回复。
            </CardDescription>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="flex flex-wrap items-center gap-1.5">
              <span className="text-xs text-muted-foreground">常见场景速填：</span>
              {HR_PRESETS.map((p) => (
                <button
                  key={p.label}
                  type="button"
                  onClick={() => editReply(p.text, hrIntent)}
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
                onChange={e => editReply(e.target.value, hrIntent)}
                placeholder="例如：您好，看了您的简历很感兴趣，方便聊聊目前薪资和期望薪资吗？"
                className="text-xs"
              />
            </div>
            <div className="flex flex-wrap items-center gap-3">
              <Input
                value={hrIntent}
                onChange={e => editReply(hrMessage, e.target.value)}
                placeholder="补充诉求（可选）：如期望不低于 25K / 最快两周到岗 / 想先了解业务方向"
                className="h-9 max-w-md text-xs"
              />
              <Button type="button" disabled={locked || replyBusy} onClick={() => void handleDraftHrReply()}>
                {replyBusy ? <Loader2 className="mr-1.5 h-4 w-4 animate-spin" /> : <MessageSquareQuote className="mr-1.5 h-4 w-4" />}
                {replyBusy ? '正在起草回复…' : '一键起草回复'}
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
                针对岗位生成面试题。每道题单独保留本次练习的回答，重新出题会清空旧回答。
              </CardDescription>
            </div>
            <Button type="button" disabled={locked || questionBusy} onClick={() => void handleGenerateQuestions()}>
              {questionBusy ? <Loader2 className="mr-1.5 h-4 w-4 animate-spin" /> : <Mic className="mr-1.5 h-4 w-4" />}
              {questionBusy ? '面试官出题中…' : questions.length > 0 ? '重新生成面试题' : '生成针对性面试题'}
            </Button>
          </CardHeader>
          <CardContent className="space-y-4">
            {questions.length === 0 ? (
              <div className="rounded-lg border border-dashed py-10 text-center text-xs text-muted-foreground">
                选择上方候选岗位或粘贴 JD 后，点击「生成针对性面试题」开始练习。
              </div>
            ) : (
              <div className="grid gap-4 lg:grid-cols-12">
                <div className="space-y-2 lg:col-span-5">
                  {questions.map((q, idx) => {
                    const selected = idx === activeQuestionIdx
                    return (
                      <button
                        key={q.id}
                        type="button"
                        aria-pressed={selected}
                        onClick={() => {
                          if (selected) return
                          cancelPending()
                          setActiveQuestionIdx(idx)
                          setEvalResult(null)
                        }}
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
                    aria-label={`第 ${activeQuestionIdx + 1} 题的模拟回答`}
                    onChange={e => {
                      cancelPending()
                      setEvalResult(null)
                      setAnswers({ ...answers, [activeQuestionIdx]: e.target.value })
                    }}
                    placeholder="按 STAR 结构（背景 Situation -> 任务 Task -> 你的核心行动 Action -> 量化结果 Result）写下你的模拟回答…"
                    className="text-xs leading-relaxed"
                  />

                  <div className="flex justify-end">
                    <Button type="button" disabled={locked || evalBusy || questionBusy || !userAnswer.trim()} onClick={() => void handleEvaluateAnswer()}>
                      {evalBusy ? <Loader2 className="mr-1.5 h-4 w-4 animate-spin" /> : <CheckCircle2 className="mr-1.5 h-4 w-4" />}
                      {evalBusy ? '面试官评分中…' : '提交回答并 STAR 评分'}
                    </Button>
                  </div>

                  {evalResult && (
                    <div className="space-y-3 rounded-xl border bg-card p-4 text-xs">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div className="flex items-center gap-2">
                          <span className="rounded-md bg-primary px-2.5 py-1 text-sm font-bold text-primary-foreground">
                            {evalResult.score} 分{evalResult.level && ` · ${evalResult.level}`}
                          </span>
                        </div>
                        <div className="flex flex-wrap gap-1.5">
                          {([
                            ['S 情境', evalResult.starCheck.situation],
                            ['T 任务', evalResult.starCheck.task],
                            ['A 行动', evalResult.starCheck.action],
                            ['R 结果', evalResult.starCheck.result],
                          ] as Array<[string, boolean | undefined]>).map(([label, ok]) => (
                            <span
                              key={label}
                              className={`inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[11px] font-medium ${
                                typeof ok !== 'boolean' ? 'bg-muted text-muted-foreground' : ok
                                  ? 'bg-emerald-100 text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300'
                                  : 'bg-amber-100 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300'
                              }`}
                            >
                              {typeof ok === 'boolean' && (ok ? <CheckCircle2 className="h-3 w-3" /> : <AlertTriangle className="h-3 w-3" />)}
                              {label} · {typeof ok !== 'boolean' ? '未评价' : ok ? '已体现' : '待完善'}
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
