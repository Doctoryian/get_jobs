'use client'

import { useState } from 'react'
import { ArrowRight, Check, Clock3, SlidersHorizontal } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { API_BASE } from '@/lib/api'
import { JD_SOURCES } from '@/lib/workspace'
import {
  conditionNames, isClosedCandidate, parseMinutes,
  type CandidateCare, type CandidateItem, type ConditionKey, type Preferences,
} from '@/lib/candidate-pool'
import { CopyButton, Dialog } from '../workspace/ui'

const lanes = {
  READY: ['可核对投递', '仅显示通过当前门槛、岗位与材料核对的记录。启动前仍会检查额度。'],
  MANUAL: ['无 AI · 本人核对', '仅列出抓岗时未启用 AI 评分的岗位。核对原岗、材料和账号后，一次确认整批沟通或申请。不会把评分失败或已拦截的岗位当成达标。'],
  VERIFY: ['需核实', '查看未评分、未达标、缺少材料或命中过滤规则的岗位，原记录不会被删除。'],
  STALE: ['长期未观察', '超过 30 天没有新观察，暂停投递。重新抓到后再判断，不等于岗位已关闭。'],
  ARCHIVED: ['已归档', '包括普通归档、不再投递和明确关闭的岗位。恢复不会解除闭岗限制。'],
  EXCLUDED: ['不再投递', '仅跳过同一平台的这个岗位编号，直到你主动恢复。这里不套用已保存的偏好。'],
  ACTED: ['已有操作', '本机曾发起沟通或申请；到原平台核实结果，再转入求职进度。'],
  ALL: ['全部记录', '包含暂不可选的岗位。使用右侧条件核实福利和通勤，不影响既有评分。'],
} as const
export type Lane = keyof typeof lanes
const keys = Object.keys(conditionNames) as ConditionKey[]
const sources = { ...JD_SOURCES, JD: '岗位描述', SALARY: '薪资栏', TITLE: '职位名', AI: '匹配说明', USER: '本人核实', MIXED: '多条依据' }
const verdicts = { YES: '符合', NO: '不符', VERIFY: '待核实', CONFLICT: '说法不一' }

export function CandidateLanes({ lane, prefs, onLane, edit }: {
  lane: Lane; prefs: Preferences; onLane: (lane: Lane) => void; edit: () => void
}) {
  const labels: string[] = prefs.keys.map(key => conditionNames[key])
  if (prefs.commuteMax !== null) labels.push('单程 ≤ ' + prefs.commuteMax + ' 分钟')
  return <div className="space-y-2 border-b pb-3">
    <div className="flex flex-wrap items-center justify-between gap-3">
      <fieldset aria-label="岗位去向" className="flex min-w-0 flex-wrap gap-1 rounded-xl bg-muted/70 p-1">
        {(Object.keys(lanes) as Lane[]).filter(key => key !== 'EXCLUDED').map(key => <button key={key} type="button"
          aria-pressed={key === lane || (key === 'ARCHIVED' && lane === 'EXCLUDED')}
          className="min-h-8 rounded-lg px-2.5 text-xs font-medium text-muted-foreground transition hover:text-primary aria-pressed:bg-background aria-pressed:text-primary aria-pressed:shadow-sm"
          onClick={() => onLane(key)}>{lanes[key][0]}</button>)}
      </fieldset>
      {lane !== 'EXCLUDED' && <Button variant={labels.length ? 'default' : 'outline'} size="sm" onClick={edit}>
        <SlidersHorizontal className="mr-1 size-3.5" />我在意的条件{labels.length > 0 && ' · ' + labels.length}
      </Button>}
    </div>
    {(lane === 'ARCHIVED' || lane === 'EXCLUDED') && <fieldset aria-label="归档范围" className="flex flex-wrap gap-2">
      {(['ARCHIVED', 'EXCLUDED'] as const).map(key => <button key={key} type="button" aria-pressed={key === lane}
        className="min-h-8 rounded-full border px-3 text-xs font-medium hover:text-primary aria-pressed:border-primary/40 aria-pressed:bg-primary/10 aria-pressed:text-primary"
        onClick={() => onLane(key)}>{key === 'ARCHIVED' ? '全部归档' : '不再投递'}</button>)}
    </fieldset>}
    <p className="text-xs leading-5 text-muted-foreground">{lanes[lane][1]}</p>
    {lane !== 'EXCLUDED' && labels.length > 0 && <p className="text-xs leading-5 text-primary">
      {prefs.strict ? '只看全部明确满足' : '符合项多的优先'} · {labels.join('、')}。只筛选候选列表，不改变自动找岗规则。
    </p>}
  </div>
}

export function PreferenceDialog({ value, close, apply }: { value: Preferences; close: () => void; apply: (next: Preferences) => void }) {
  const [selected, setSelected] = useState(value.keys)
  const [strict, setStrict] = useState(value.strict)
  const [time, setTime] = useState(String(value.commuteMax ?? ''))
  const minutes = parseMinutes(time)
  const count = selected.length + (minutes == null ? 0 : 1)
  return <Dialog title="我在意的条件" subtitle="只在当前浏览器记住筛选。未知不算符合，人工核实优先于岗位原文，AI 推测不计入。" onClose={close}>
    <div className="space-y-5 text-sm">
      <div className="grid grid-cols-2 gap-2 sm:grid-cols-3">
        {keys.map(key => <button type="button" key={key} aria-pressed={selected.includes(key)}
          className="flex min-h-10 items-center justify-between gap-1 rounded-xl border px-3 text-left text-xs transition hover:border-primary aria-pressed:border-primary/50 aria-pressed:bg-primary/10 aria-pressed:font-semibold aria-pressed:text-primary"
          onClick={() => setSelected(prev => prev.includes(key) ? prev.filter(k => k !== key) :
            [...prev.filter(k => !(key === 'month13' && k === 'month14' || key === 'month14' && k === 'month13')), key])}>
          {conditionNames[key]}{selected.includes(key) && <Check className="size-3.5 shrink-0" aria-hidden />}
        </button>)}
      </div>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <label htmlFor="commute-limit" className="flex items-center gap-2"><Clock3 className="size-4 text-primary" />单程通勤上限</label>
        <div className="flex items-center gap-2"><Input id="commute-limit" inputMode="numeric" placeholder="不限" className="w-24" value={time}
          onChange={e => setTime(e.target.value)} aria-invalid={minutes === undefined} />分钟</div>
      </div>
      <p className="text-xs text-muted-foreground">只比较你在每个岗位填写的分钟数，不收集住址，也不把同城视为离家近。</p>
      {minutes === undefined && <p role="alert">请输入 0–360 的整数，或留空。</p>}
      <fieldset className="space-y-2 rounded-xl bg-muted/60 p-3 text-sm">
        <legend className="sr-only">条件筛选方式</legend>
        <label className="flex items-center gap-2"><input type="radio" name="strength" checked={!strict} onChange={() => setStrict(false)} />优先显示符合项多的岗位，保留其他机会</label>
        <label className="flex items-center gap-2"><input type="radio" name="strength" checked={strict} onChange={() => setStrict(true)} />只看全部明确满足的岗位</label>
      </fieldset>
      <div className="flex flex-wrap justify-between gap-2">
        <Button variant="ghost" onClick={() => { setSelected([]); setTime(''); setStrict(false) }}>重置条件</Button>
        <Button disabled={minutes === undefined} onClick={() => {
          if (minutes !== undefined) apply({ keys: selected, commuteMax: minutes, strict: count > 0 && strict })
        }}>{count ? '应用 ' + count + ' 项条件' : '不限制条件'}<ArrowRight className="ml-1 size-4" /></Button>
      </div>
    </div>
  </Dialog>
}

export function ConditionsDialog({ item, care, prefs, disabled, close, saved }: {
  item: CandidateItem; care: CandidateCare; prefs: Preferences; disabled: boolean; close: () => void; saved: (archived: boolean) => void
}) {
  const [answers, setAnswers] = useState(care.answers)
  const [time, setTime] = useState(String(care.commuteMinutes ?? ''))
  const [archive, setArchive] = useState(care.archived)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const minutes = parseMinutes(time)
  const ordered = [...prefs.keys, ...keys.filter(k => !prefs.keys.includes(k))]
  const ask = prefs.keys.filter(k => {
    const fact = care.conditions[k]
    return answers[k] === undefined && (!fact || fact.source === 'USER' || ['CONFLICT', 'VERIFY'].includes(fact.state))
  })
  const question = '您好，想进一步了解这个岗位的' + ask.map(k => conditionNames[k]).join('、') + '，方便介绍一下实际安排吗？谢谢。'
  async function save() {
    if (disabled || busy || minutes === undefined) return
    setBusy(true)
    setError('')
    try {
      const reply = await fetch(API_BASE + '/api/match/candidates/' + item.id + '/care', {
        method: 'PUT', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ revision: care.revision, answers, commuteMinutes: minutes, archived: archive }),
      })
      const result = await reply.json()
      if (!reply.ok || result?.success !== true || result.care?.revision !== care.revision + 1 || result.care.archived !== archive) {
        setError(reply.status === 409 ? '记录已变化或有任务未结束。请关闭后刷新核对，未覆盖其他修改。' :
          reply.status === 400 ? '请检查条件是否矛盾，例如同时选择有 14 薪和不足 13 薪。' : '没能确认保存结果，请刷新后再核对。')
        return
      }
      saved(archive)
    } catch {
      setError('没能确认保存结果，请刷新后再核对。')
    } finally {
      setBusy(false)
    }
  }
  const visible = ordered.filter(k => prefs.keys.includes(k) || care.conditions[k])
  const others = ordered.filter(k => !visible.includes(k))
  function conditionRow(key: ConditionKey) {
    const fact = care.conditions[key]
    return <div className="min-w-0 rounded-xl border p-3" key={key}>
      <div className="flex flex-wrap items-center justify-between gap-1.5">
        <strong className="text-sm">{conditionNames[key]}</strong>
        <select className="min-h-8 rounded-lg border bg-background px-1.5 text-xs" aria-label={'核实' + conditionNames[key]}
          disabled={busy} value={answers[key] == null ? '' : String(answers[key])} onChange={e => {
            const next = { ...answers }
            if (e.target.value === '') delete next[key]
            else next[key] = e.target.value === 'true'
            setAnswers(next)
          }}>
          <option value="">按原文判断</option><option value="true">确认符合</option><option value="false">确认不符</option>
        </select>
      </div>
      <p className="mt-1.5 break-words text-xs leading-5 text-muted-foreground [overflow-wrap:anywhere]">
        {fact ? <><span className={fact.state === 'YES' ? 'text-primary' : 'font-medium text-foreground'}>{verdicts[fact.state]} · {sources[fact.source]}</span>：{fact.evidence}</> : '未提及，建议核实'}
      </p>
    </div>
  }

  return <Dialog wide title="岗位条件与依据" subtitle={item.companyName + ' · ' + item.jobName} onClose={close}>
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl bg-primary/[.06] p-3 text-sm">
        <label htmlFor="commute-minutes">我的单程通勤 · 分钟</label>
        <Input id="commute-minutes" className="w-32 bg-background" value={time} inputMode="numeric" placeholder="未知，留空"
          disabled={busy} aria-invalid={minutes === undefined} onChange={e => setTime(e.target.value)} />
      </div>
      {minutes === undefined && <p role="alert">通勤分钟数须为 0–360 的整数，未知请留空。</p>}
      {ask.length > 0 && <div className="rounded-xl border p-3 text-sm">
        <p className="mb-2 leading-6">{question}</p>
        <CopyButton key={question} text={question} label="复制待核实问题" notify={(message, failed) => setError(failed ? message : '')} />
      </div>}
      <p className="text-xs leading-5 text-muted-foreground">先列出你在意的条件。下拉框只记录本人核实结果，不改平台资料；清除后重新按原文判断。</p>
      {visible.length > 0 && <div className="grid gap-2 md:grid-cols-2">{visible.map(conditionRow)}</div>}
      {others.length > 0 && <details className="rounded-xl border bg-muted/20 p-3">
        <summary className="cursor-pointer text-sm font-medium text-primary">核实其他条件（{others.length} 项未提及）</summary>
        <div className="mt-3 grid gap-2 md:grid-cols-2">{others.map(conditionRow)}</div>
      </details>}
      {care.excluded && <p className="rounded-xl bg-muted/60 p-3 text-sm">此岗已设为不再投递。编辑条件不会恢复采集，请在卡片上选择「恢复此岗」。</p>}
      {!care.excluded && !item.delivered && !item.deliveryTrace && !item.radar?.actionPending && (!isClosedCandidate(item) || care.archived) &&
        <label className="flex items-start gap-2 rounded-xl bg-muted/60 p-3 text-sm">
          <input type="checkbox" className="mt-1 accent-primary" disabled={busy} checked={archive} onChange={e => setArchive(e.target.checked)} />
          <span>手动归档此岗位<span className="mt-1 block text-xs text-muted-foreground">
            {care.canExclude === false && (care.stale ? '长期未观察，只能普通归档。' : '岗位编号不可靠，只能普通归档。')}
            仍会采集岗位变化，但不自动投递。取消勾选并保存可恢复。
          </span></span>
        </label>}
      {disabled && <p role="status" className="text-sm">任务进行中或状态尚未核实，暂不能修改。</p>}
      {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
      <div className="flex flex-wrap justify-end gap-2">
        <Button variant="outline" onClick={close}>取消</Button>
        <Button disabled={disabled || busy || minutes === undefined} onClick={() => void save()}>
          {busy ? '保存中…' : archive !== care.archived ? archive ? '保存并归档' : '保存并恢复' : '保存核实结果'}
        </Button>
      </div>
    </div>
  </Dialog>
}
