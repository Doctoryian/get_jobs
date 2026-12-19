'use client'

import { useId, useState } from 'react'
import ServiceSettingsLink from '@/app/ai-config/ServiceSettingsLink'
import { Scale } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { isClosedCandidate, type CandidateItem } from '@/lib/candidate-pool'
import { offlineOnly, type SecondOpinion } from '@/lib/blind-review'

type Preview = { title: string; jd: string; criteria: string }
const dimensions = { duties: '职责契合', skills: '任职条件', employment: '用工关系', clarity: '描述完整度' }
const options: Record<string, string> = {
  strong: '明确匹配', partial: '部分匹配', weak: '有冲突', unknown: '信息不足',
  risk: '有外包或驻场线索', direct: '描述为直招', clear: '说明清晰', vague: '描述不完整',
}
type Result = {
  answers: Record<keyof typeof dimensions, { choice: string; confidence: number }>
  score: number | null; difference: number | null; verify: boolean
}

async function request(action: 'status' | 'preview' | 'review', body?: object) {
  const response = await fetch(`/api/match/jev/${action}`, body ? {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
  } : { cache: 'no-store' })
  const value = await response.json()
  if (!response.ok) throw new Error(typeof value?.message === 'string' ? value.message : '未完成复评，原分未变。')
  return value
}

function Assessment({ result, threshold, preview }: { result: Result; threshold: number; preview: Preview }) {
  const diff = result.difference
  const crossesThreshold = result.score != null && diff != null &&
    (result.score >= threshold) !== (result.score - diff >= threshold)
  const { duties, skills, employment } = result.answers
  const checks: string[] = []
  if (result.score == null) checks.push('补齐岗位职责、硬性要求和你已有的技能，再判断是否匹配。')
  if (duties.choice === 'weak') checks.push('主要职责与你的方向有冲突，先向招聘方确认实际工作内容。')
  if (skills.choice === 'weak' || skills.choice === 'partial') checks.push('对照任职条件，确认哪些是硬门槛，哪些可以用项目经历补足。')
  if (employment.choice !== 'direct' || employment.confidence < 0.6) checks.push('先核实劳动合同签约方、实际工作地点和是否驻场。')
  if (crossesThreshold) checks.push(`两次判断分处当前 ${threshold} 分门槛两侧。请对照 JD，核实原简历和这次填写的条件是否一致。`)
  else if (diff != null && Math.abs(diff) >= 15) checks.push('两次判断相差较大，请对照原匹配依据，检查目标条件和简历是否一致。')
  return <div className="space-y-3" role="status">
    <p className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
      <strong className="text-base">{result.score == null ? '证据不足，暂不给分' : `独立复评 ${result.score} 分`}</strong>
      {diff != null && <span>{diff === 0 ? '与原分相同' : `比原分${diff > 0 ? '高' : '低'} ${Math.abs(diff)} 分`}</span>}
      {(result.verify || crossesThreshold) && <strong className="text-amber-800 dark:text-amber-300">建议人工核实</strong>}
    </p>
    <dl className="grid gap-2 sm:grid-cols-2 lg:grid-cols-4">
      {(Object.keys(dimensions) as (keyof typeof dimensions)[]).map(key => {
        const answer = result.answers[key]
        return <div key={key} className="rounded-lg border bg-background px-3 py-2">
          <dt className="text-muted-foreground">{dimensions[key]}</dt>
          <dd className="mt-1 font-semibold">{options[answer.choice]}{answer.confidence < 0.6 && ' · 待核实'}</dd>
          <dd className="text-muted-foreground">置信度 {Number((answer.confidence * 100).toFixed(1))}%</dd>
        </div>
      })}
    </dl>
    {!!checks.length && <ul className="list-disc space-y-1 pl-4">{checks.map(check => <li key={check}>{check}</li>)}</ul>}
    <details>
      <summary className="cursor-pointer font-medium">查看这次判断的依据</summary>
      <p className="mt-1 whitespace-pre-wrap"><strong>目标与技能：</strong>{preview.criteria}</p>
      <p className="mt-1 whitespace-pre-wrap"><strong>{preview.title}：</strong>{preview.jd}</p>
    </details>
    <details>
      <summary className="cursor-pointer font-medium">这次怎么打分？</summary>
      <p>职责占 60 分、任职条件占 40 分。明确匹配得满分、部分匹配得一半、冲突得零分。描述不清、关键项未知或置信度低于 60% 时不打分。分差达到 15 分或跨过页面所示门槛会提示复核。</p>
    </details>
    <p className="text-muted-foreground">分数只反映你填写的条件与岗位的契合度，不是录用概率。复评不会改变原分、过滤规则或投递资格。</p>
  </div>
}

export default function JevReview({ item, threshold, onResult, onBusy }: {
  item: CandidateItem; threshold: number; onResult?: (result: SecondOpinion | null) => void; onBusy?: (busy: boolean) => void
}) {
  const id = useId()
  const [open, setOpen] = useState(false)
  const [available, setAvailable] = useState(false)
  const [criteria, setCriteria] = useState('')
  const [preview, setPreview] = useState<Preview | null>(null)
  const [confirmed, setConfirmed] = useState(false)
  const [busy, setBusy] = useState(false)
  const [result, setResult] = useState<Result | null>(null)
  const [error, setError] = useState('')
  if (isClosedCandidate(item) || !item.jdSummary?.trim() || offlineOnly(item)) return null

  function reset() {
    onResult?.(null)
    setPreview(null)
    setConfirmed(false)
    setResult(null)
    setError('')
  }

  async function act(step: 'status' | 'preview' | 'review') {
    if (busy || (step === 'review' && (!preview || !confirmed))) return
    setBusy(true)
    onBusy?.(true)
    setError('')
    const input = { candidateId: item.id, criteria }
    try {
      if (step === 'status') {
        setOpen(true)
        // 未发送的预览必须重新确认；已完成的判断和依据保留在本岗。
        if (!result) setPreview(null)
        setConfirmed(false)
        setAvailable(false)
        setAvailable((await request('status')).available === true)
      } else if (step === 'preview') {
        const state = (await request('preview', input)).preview
        if (!state?.jd || !state.criteria) throw new Error('预览内容不完整，请刷新岗位。')
        setPreview(state)
      } else {
        const response = await request('review', { ...input, preview, confirmed })
        const allowed: Record<string, string[]> = {
          duties: ['strong', 'partial', 'weak', 'unknown'], skills: ['strong', 'partial', 'weak', 'unknown'],
          employment: ['direct', 'risk', 'unknown'], clarity: ['clear', 'vague', 'unknown'],
        }
        if (!Object.keys(dimensions).every(key => allowed[key].includes(response?.answers?.[key]?.choice) &&
          Number.isFinite(response.answers[key].confidence) && response.answers[key].confidence >= 0 && response.answers[key].confidence <= 1)
          || ![null, 0, 20, 30, 40, 50, 60, 70, 80, 100].includes(response.score)) {
          throw new Error('复评结果不完整，原分未变。')
        }
        onResult?.({ score: response.score, employment: response.answers.employment.choice })
        setResult(response)
      }
    } catch (failure) {
      setError(failure instanceof Error && !(failure instanceof TypeError || failure instanceof SyntaxError)
        ? failure.message : '本机服务未正常响应，请检查连接。未自动重试。')
      if (!result) setPreview(null)
    } finally {
      setConfirmed(false)
      setBusy(false)
      onBusy?.(false)
    }
  }

  return <div className="mt-3 border-t pt-2.5 text-xs leading-5 [overflow-wrap:anywhere]">
    <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
      <Button size="sm" variant="outline" type="button" aria-expanded={open} aria-controls={id} disabled={busy}
        onClick={() => { if (open) { setOpen(false); setCriteria(''); reset() } else void act('status') }}>
        <Scale className="mr-1 size-4" aria-hidden />{open ? '收起复评' : 'Jev 独立复评'}
      </Button>
      <span className="text-muted-foreground">{open ? '仅限本岗 · 不影响原分和投递' : '可选 · 按你的目标再判断一次'}</span>
    </div>
    {open && <section id={id} aria-label="Jev 辅助判断" className="mt-3 space-y-3 rounded-lg bg-muted/50 p-3 sm:p-4">
      {error && <p role="alert" className="text-destructive">{error}</p>}
      {!available && !busy && !error && <p>Jev 已停用或未检测到有效的 TYPESAFE_API_KEY。请检查本机环境变量和启停状态。</p>}
      {!busy && <ServiceSettingsLink section="jev" onReturn={() => void act('status')}
        className="inline-flex font-medium text-primary hover:underline">Jev 设置 ↗</ServiceSettingsLink>}
      {available && !result && <>
        <p>仅在你确认后向 TypeSafe 云端发送下方三项，可能产生 API 费用。不附带简历、账号、原分或历史对话。请勿粘贴简历，预览时也请检查 JD 是否含个人信息。</p>
        <label className="block space-y-1">
          <span className="font-medium">目标职责与已有技能</span>
          <textarea value={criteria} disabled={busy} rows={2} maxLength={400}
            placeholder="例如：希望做供应链数据分析，熟悉 SQL、库存周转和报表开发。不要填写姓名、联系方式或密钥。"
            className="block w-full rounded-md border bg-background px-3 py-2 text-sm focus-visible:outline-primary"
            onChange={event => { setCriteria(event.target.value); reset() }} />
        </label>
        {!preview ? <Button type="button" size="sm" variant="outline" disabled={!criteria.trim() || busy}
          onClick={() => void act('preview')}>本机预览外发内容</Button> : <>
          <div className="space-y-1.5 rounded-md border bg-background p-3">
            <p><strong>岗位：</strong>{preview.title}</p>
            <p><strong>条件：</strong>{preview.criteria}</p>
            <label className="block"><strong>待发送的岗位描述</strong>
              <textarea className="mt-1 block w-full rounded-md border bg-muted/40 p-2 focus-visible:outline-primary"
                readOnly rows={5} value={preview.jd} />
            </label>
          </div>
          <label className="flex items-start gap-2">
            <input type="checkbox" className="mt-0.5 size-4 shrink-0 accent-primary" checked={confirmed} disabled={busy}
              onChange={event => setConfirmed(event.target.checked)} />
            已核对以上内容无个人隐私，同意仅本次发送给 TypeSafe
          </label>
          <Button type="button" size="sm" disabled={!confirmed || busy} onClick={() => void act('review')}>发送并复评一次</Button>
        </>}
      </>}
      {busy && <p role="status">{confirmed ? '正在等待 Jev 返回分项判断…' : '正在读取本机资料…'}</p>}
      {result && preview && <><Assessment result={result} threshold={threshold} preview={preview} />
        <Button type="button" size="sm" variant="outline" onClick={reset}>调整条件后重新预览</Button></>}
    </section>}
  </div>
}
