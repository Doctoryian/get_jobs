'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import Link from 'next/link'
import { Clock, Play, RefreshCw } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { API_BASE } from '@/lib/api'
import {
  deliveryBlock, isDeliveryStatus, postTask, sameSchedule, scheduleIssue, type DeliveryStatus, type ScheduleFields,
} from '@/lib/delivery-status'

const platforms: Record<string, string> = {
  boss: 'BOSS直聘', liepin: '猎聘', '51job': '前程无忧', zhilian: '智联招聘',
}
const endpoint = `${API_BASE}/api/match/schedule`
type Saved = DeliveryStatus & ScheduleFields
type Draft = ScheduleFields & { scheduleRevision?: string | null }

function fields(draft: Draft) {
  const times = draft.timesText.split(/[,，;；]/).map(t => t.trim().padStart(5, '0'))
  return {
    enabled: draft.enabled, weekdaysOnly: draft.weekdaysOnly, mode: draft.mode,
    timesText: [...new Set(times)].join(', '), platforms: draft.platforms, dailyLimit: Number(draft.dailyLimit),
  }
}

function summary(rule: ScheduleFields) {
  return `${rule.platforms.map(p => platforms[p]).join('、')} · ${rule.weekdaysOnly ? '周一至周五' : '每天'} ${rule.timesText} · 每日上限 ${rule.dailyLimit} 个岗位`
}

function valid(value: Saved | null): value is Saved {
  return isDeliveryStatus(value) &&
    typeof value.enabled === 'boolean' && typeof value.weekdaysOnly === 'boolean' &&
    ['scan', 'deliver'].includes(value.mode) && Array.isArray(value.platforms) &&
    typeof value.timesText === 'string' && !scheduleIssue(value) && !!(value.scheduleRevision || value.scheduleError)
}

export default function SchedulePanel({ refreshKey }: { refreshKey: number }) {
  const [saved, setSaved] = useState<Saved | null>(null)
  const [editing, setEditing] = useState<Draft | null>(null)
  const [pending, setPending] = useState(false)
  const [readFailed, setReadFailed] = useState(false)
  const [notice, setNotice] = useState<{ text: string; error?: boolean; unknown?: boolean }>()
  const version = useRef(0)
  // 旧读请求不能在提交、切换页面或刷新后覆盖新回执。
  const invalidateRead = useCallback(() => ++version.current, [])
  const refresh = useCallback(async (manual = false) => {
    const id = invalidateRead()
    try {
      const res = await fetch(endpoint, { cache: 'no-store', signal: AbortSignal.timeout(15_000) })
      const json = await res.json()
      if (id !== version.current) return
      if (!res.ok || json?.success !== true || !valid(json.data)) throw new Error('未能读取完整规则')
      setSaved(json.data)
      setReadFailed(false)
      if (manual) setNotice(undefined)
    } catch {
      if (id === version.current) setReadFailed(true)
    }
  }, [invalidateRead])

  useEffect(() => {
    if (pending) return
    const onFocus = () => void refresh()
    onFocus()
    window.addEventListener('focus', onFocus)
    return () => { invalidateRead(); window.removeEventListener('focus', onFocus) }
  }, [refresh, refreshKey, pending, invalidateRead])

  useEffect(() => {
    if (!saved?.busy || pending) return
    const timer = window.setInterval(() => void refresh(), 5000)
    return () => window.clearInterval(timer)
  }, [saved?.busy, pending, refresh])

  const draft = editing ?? saved
  const previewOnly = !!(saved?.noAiKey || saved?.aiConfigError)
  const armBlocked = previewOnly && draft?.enabled && draft.mode === 'deliver'
  const issue = draft ? scheduleIssue(draft) : ''
  const stale = !!editing && editing.scheduleRevision !== saved?.scheduleRevision
  const dirty = !!draft && !!saved && (!sameSchedule(draft, saved) || stale)
  const cannotRun = pending || dirty || readFailed || !!notice?.unknown || !saved?.scheduleRevision || !!saved.scheduleError
  const edit = (patch: Partial<ScheduleFields>) => {
    if (draft) setEditing({ ...draft, ...patch })
    if (!notice?.unknown) setNotice(undefined)
  }

  const save = async () => {
    if (!draft || !saved || armBlocked || issue || stale || pending || readFailed || notice?.unknown) return
    const next = fields(draft)
    const confirmed = next.enabled && next.mode === 'deliver'
    if (confirmed && !window.confirm(`确认开启定时自动投递？\n${summary(next)}。\n将按已保存的筛选条件重新找岗，向招聘方发起沟通或申请，不限于勾选岗位。`)) return
    setPending(true)
    setNotice(undefined)
    try {
      const res = await fetch(endpoint, {
        method: 'PUT', headers: { 'Content-Type': 'application/json' }, signal: AbortSignal.timeout(30_000),
        body: JSON.stringify({ ...next, scheduleRevision: draft.scheduleRevision ?? undefined, confirmed }),
      })
      const json = await res.json()
      if (res.status === 409) {
        setNotice({ text: '规则已在别处更新，本次未保存。请核对当前规则，放弃草稿后再编辑。', error: true })
      } else if (res.status === 400 && json?.success === false) {
        const message = typeof json.message === 'string' ? json.message.trim() : ''
        setNotice({ text: message || '本次未保存，请核对时间、平台和上限。配置损坏时请先保存为暂停状态。', error: true })
      } else if (res.ok && json?.success === true && valid(json.data) && !json.data.scheduleError && sameSchedule(json.data, next)) {
        setEditing(null)
        setSaved(json.data)
        setNotice({ text: next.enabled ? `定时${confirmed ? '自动投递' : '预览'}已开启：${summary(next)}。` : '已保存，定时任务当前暂停。' })
      } else {
        throw new Error('保存回读不一致')
      }
    } catch {
      setNotice({ text: '未能确认保存结果，草稿已保留。请刷新规则并核对已保存的状态，勿重复提交。', error: true, unknown: true })
    } finally {
      setPending(false)
    }
  }

  const run = async (deliver: boolean) => {
    if (!saved || cannotRun || deliveryBlock(saved, deliver ? 1 : 0)) return
    if (deliver && (previewOnly || saved.mode !== 'deliver' || !window.confirm(
      `确认立即自动投递一次？\n${summary(saved)}。本轮当前最多可操作 ${saved.deliverySlots} 个岗位。\n立即按已保存的条件重新找岗并联系招聘方，不等到定时时间，不改变定时开关。`
    ))) return
    setPending(true)
    const reply = await postTask(`${endpoint}/${deliver ? 'deliver-now' : 'run-now'}`, deliver ? '投递' : '试跑',
      { scheduleRevision: saved.scheduleRevision, confirmed: deliver })
    setNotice({ text: reply.text, error: reply.kind !== 'accepted', unknown: reply.kind === 'unknown' })
    setPending(false)
  }

  const reason = deliveryBlock(saved)
  return <section className="ws-panel ws-stack" aria-label="定时任务">
    <div className="ws-heading">
      <div>
        <h2><Clock size={19} aria-hidden="true" />每日定时定量调度（全渠道统一配额）</h2>
        <p>试跑只抓岗，AI 评分可选。定时任务会在设定时间后 0–12 分钟内启动，遇到人工接管或非安全时段时跳过。</p>
      </div>
      <Button type="button" size="sm" variant="outline" disabled={pending} onClick={() => void refresh(true)}>
        <RefreshCw size={14} aria-hidden />刷新规则
      </Button>
    </div>
    {readFailed && <p role="alert">无法核实当前定时规则，已暂停提交。请检查本机服务后刷新。</p>}
    {saved && draft && <>
      <div className="space-y-1 rounded-lg border bg-muted/40 px-3 py-2 text-sm leading-6">
        {saved.scheduleError ? <p role="alert">{saved.scheduleError} 以下是修复草稿，请先保存为暂停状态。</p>
          : <p><strong>已保存 · {saved.enabled ? '已开启' : '已暂停'} · {saved.mode === 'scan' ? '仅预览' : '自动投递'}</strong>　{summary(saved)}</p>}
        <p className="text-xs text-muted-foreground">今日已用 {saved.todayDeliveredCount ?? '—'}/{saved.dailyLimit} · 本轮可操作 {saved.deliverySlots} 个岗位（四平台共享，含待核实占用）</p>
      </div>
      {saved.aiConfigError && <p role="alert" className="text-sm text-destructive">{saved.aiConfigError}</p>}
      {saved.noAiKey && <p role="status" className="text-sm leading-6">
        未接入 AI 时可定时预览。请在「执行模式」选择「只预览」，抓岗后到
        <Link className="font-medium text-primary underline" href="/candidates?manual=true" prefetch={false}>无 AI · 本人核对</Link>
        勾选岗位并确认沟通或申请。
        {saved.enabled && saved.mode === 'deliver' && '原自动投递规则仍开启，当前不执行。接入 AI 后将在后续时段恢复；如不需要请取消启用并保存。'}
      </p>}
      <fieldset disabled={pending} className="min-w-0 space-y-4 text-xs">
        <label className="flex cursor-pointer items-center gap-2 text-sm font-medium">
          <input type="checkbox" className="h-4 w-4 accent-primary" checked={draft.enabled} onChange={e => edit({ enabled: e.target.checked })} />
          启用每日定时定量自动任务
        </label>
        <div className="grid gap-4 md:grid-cols-3">
          <label className="space-y-1.5" htmlFor="schedule-times">每天执行时间点（逗号分隔）
            <Input id="schedule-times" value={draft.timesText} onChange={e => edit({ timesText: e.target.value })} placeholder="例如：10:00, 15:30" />
          </label>
          <label className="space-y-1.5" htmlFor="schedule-daily-limit">全渠道每日投递上限（1–80）
            <Input id="schedule-daily-limit" type="text" inputMode="numeric" value={draft.dailyLimit} onChange={e => edit({ dailyLimit: e.target.value })} />
          </label>
          <label className="space-y-1.5">执行模式
            <select className="w-full rounded-md border border-input bg-background px-3 py-2 text-sm" value={draft.mode}
              onChange={e => edit({ mode: e.target.value === 'deliver' ? 'deliver' : 'scan' })}>
              <option value="scan">只预览 · 抓岗（AI 评分可选）</option>
              <option value="deliver">自动投递 · 联系招聘方</option>
            </select>
          </label>
        </div>
        <div className="flex flex-wrap items-center gap-3">
          <span className="font-medium">参与平台：</span>
          {Object.entries(platforms).map(([key, label]) => <label key={key} className="inline-flex items-center gap-1.5">
            <input type="checkbox" className="accent-primary" checked={draft.platforms.includes(key)}
              onChange={e => edit({ platforms: e.target.checked ? [...draft.platforms, key] : draft.platforms.filter(p => p !== key) })} />{label}
          </label>)}
          <label className="inline-flex items-center gap-1.5">
            <input type="checkbox" className="accent-primary" checked={draft.weekdaysOnly} onChange={e => edit({ weekdaysOnly: e.target.checked })} />仅工作日执行（周一至周五）
          </label>
        </div>
      </fieldset>
      {(issue || dirty) && <p role="status" className="text-sm text-amber-800 dark:text-amber-300">
        {issue || (stale ? '已保存的规则已变化，请对照上方最新配置并放弃旧草稿。' : '有未保存的修改。请先保存或放弃草稿，再试跑或投递。')}
      </p>}
      <div className="flex flex-wrap gap-2">
        <Button type="button" size="sm" disabled={pending || readFailed || !!armBlocked || !!notice?.unknown || stale || !!issue || (!dirty && !saved.scheduleError) ||
          (!!saved.scheduleError && draft.enabled)} onClick={() => void save()}>保存定时定量配置</Button>
        {editing && <Button type="button" size="sm" variant="ghost" disabled={pending}
          onClick={() => { setEditing(null); if (!notice?.unknown) setNotice(undefined) }}>放弃草稿</Button>}
        <Button type="button" size="sm" variant="outline" disabled={cannotRun || !!deliveryBlock(saved, 0)} onClick={() => void run(false)}>
          <Play size={14} aria-hidden />立即试跑（只预览）
        </Button>
        {saved.mode === 'deliver' && <Button type="button" size="sm" variant="outline" disabled={cannotRun || previewOnly || !!reason}
          onClick={() => void run(true)}>立即自动投递一次</Button>}
      </div>
      {reason && <p className="text-xs text-muted-foreground">{reason}　<Link className="text-primary underline" href="/candidates" prefetch={false}>查看候选岗位与任务</Link></p>}
      {notice && <p role={notice.error ? 'alert' : 'status'} className={notice.error ? 'text-sm text-destructive' : 'text-sm text-primary'}>{notice.text}</p>}
      {saved.lastRunAt && <p className="text-xs text-muted-foreground [overflow-wrap:anywhere]">最近一次执行（{saved.lastRunAt}）：{saved.lastSummary}</p>}
    </>}
  </section>
}
