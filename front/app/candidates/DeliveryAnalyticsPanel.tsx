'use client'

import Link from 'next/link'
import { useState } from 'react'
import { BarChart3, CheckCircle2, CircleDashed, Layers3, Target } from 'lucide-react'
import { Card } from '@/components/ui/card'
import { isCount, percentage } from '@/lib/delivery-analytics'
import DeliveryAnalyticsHero from '../components/DeliveryAnalyticsHero'

type Funnel = {
  total: number; matched: number; scoreCount: number; pending: number; delivered: number
  intercepted: number; unscored: number; avgScore: number
}
export type DeliveryAnalyticsData = {
  totals: Funnel & {
    matchPending: number; skipOutsourcing: number; skipBlacklist: number; skipDuplicate: number
    skipAi: number; avgMatchScore: number
  }
  byPlatform: (Funnel & { platform: string; label: string })[]
  byKeyword: (Funnel & { keyword: string })[]
}

function count(value: number) { return isCount(value) ? value.toLocaleString('zh-CN') : '—' }

export default function DeliveryAnalyticsPanel({ analytics, minimum, scopeLabel }: {
  analytics: DeliveryAnalyticsData | null; minimum: number | null; scopeLabel: string
}) {
  const [byKeyword, setByKeyword] = useState(false)
  const totals = analytics?.totals
  if (!totals || !isCount(totals.total)) return <p className="p-3 text-sm text-muted-foreground">暂时没有可用的候选统计，请刷新重试。</p>
  const rows = byKeyword ? analytics.byKeyword ?? [] : analytics.byPlatform ?? []
  const reasons = {
    外包拦截: totals.skipOutsourcing, 黑名单拦截: totals.skipBlacklist, 跨平台去重: totals.skipDuplicate,
    'AI 未达标': totals.skipAi, 未评分待核实: totals.unscored,
  }
  return <section aria-label="候选池分析" className="space-y-3">
    <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 px-1 pt-2">
      <h3 className="flex items-center gap-2 text-sm font-semibold"><BarChart3 className="size-4 text-primary" />候选池分析</h3>
      <p className="text-xs text-muted-foreground">{scopeLabel} · 含全部本机记录，不随下方列表条件变化</p>
    </div>
    <DeliveryAnalyticsHero label="候选池概览" metrics={[
      { title: '累计扫描', value: count(totals.total), hint: '规则拦截 ' + count(totals.intercepted), icon: Layers3 },
      { title: '匹配命中率', value: percentage(totals.matched, totals.scoreCount),
        hint: '达标 ' + count(totals.matched) + ' / 已评分 ' + count(totals.scoreCount), icon: Target },
      { title: '达标待投', value: count(totals.matchPending), hint: '当前门槛 ' + (minimum ?? '—') + ' 分', icon: CircleDashed },
      { title: '已操作', value: count(totals.delivered), hint: '不代表对方已收件', icon: CheckCircle2 },
    ]} />
    <Card className="space-y-4 p-4">
      <dl className="flex flex-wrap gap-x-5 gap-y-2 text-xs">
        {Object.entries(reasons).map(([label, value]) => <div className="flex gap-2" key={label}>
          <dt className="text-muted-foreground">{label}</dt><dd className="font-semibold">{count(value)}</dd>
        </div>)}
      </dl>
      <div className="flex flex-wrap items-center justify-between gap-2 border-t pt-3">
        <fieldset className="inline-flex min-w-0 rounded-lg bg-muted p-1 text-xs font-medium" aria-label="候选分析维度">
          {['平台对比', '关键词表现'].map((label, index) => <button type="button" key={label} aria-pressed={byKeyword === !!index}
            className="rounded-md px-3 py-1.5 aria-pressed:bg-card aria-pressed:text-primary aria-pressed:shadow-sm"
            onClick={() => setByKeyword(!!index)}>{label}</button>)}
        </fieldset>
        <span className="text-xs text-muted-foreground">达标均分 {totals.matched ? count(totals.avgMatchScore) + ' 分' : '—'}</span>
      </div>
      <div className="overflow-x-auto">
        <table className="w-full min-w-[540px] text-right text-xs tabular-nums">
          <thead className="bg-muted/50 text-muted-foreground"><tr>
            {[byKeyword ? '关键词' : '平台', '扫描', '匹配达标', '待投', '已操作', '拦截', '均分', '命中率'].map(label =>
              <th key={label} className="px-2 py-2.5 font-medium first:text-left">{label}</th>)}
          </tr></thead>
          <tbody className="divide-y">
            {rows.map((row, index) => <tr key={index} className="hover:bg-muted/30">
              <th className="max-w-52 break-words px-2 py-3 text-left font-medium">
                {'keyword' in row ? row.keyword : row.label}</th>
              {[row.total, row.matched, row.pending, row.delivered, row.intercepted].map((value, i) =>
                <td key={i} className="px-2">{count(value)}</td>)}
              <td className="px-2">{row.scoreCount ? count(row.avgScore) : '—'}</td>
              <td className="px-2 font-semibold text-primary">{percentage(row.matched, row.scoreCount)}</td>
            </tr>)}
            {!rows.length && <tr><td colSpan={8} className="py-4 text-center text-muted-foreground">暂无记录</td></tr>}
          </tbody>
        </table>
      </div>
      <p className="text-xs leading-5 text-muted-foreground">命中率 = 匹配达标数 ÷ 已评分数。评分失败、资料不足和规则拦截不计入评分。待投不含手动归档、闭岗和超过 30 天未观察的记录。可勾选数还需核对岗位与材料，启动前再检查额度。
        <Link href="/#outcomes" prefetch={false} className="ml-1 font-medium text-primary hover:underline">查看本人登记的回复与面试 →</Link>
      </p>
    </Card>
  </section>
}
