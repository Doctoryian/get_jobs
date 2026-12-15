import { Radar } from 'lucide-react'
import type { CandidateItem } from '@/lib/candidate-pool'

export type RoundSummary = {
  id: number; observed: number; newCount: number; changed: number; closed: number; uncertain: number
  repeated: number; reposts: number; actions: number; recent: Array<{ id: number; startedAt: string }>
}

export const initialView = { radar: 'ALL', sort: 'SCORE', signal: 'ALL', roundId: '' }

const kindLabels = {
  NEW: '新发现', CHANGED: '有变化', REOPENED: '明确复开', CLOSED: '已关闭',
  REPEAT: '再次见到', UNKNOWN: '状态待核实', ACTION_ONLY: '操作待核实',
}

function stamp(raw?: string) {
  if (!raw || Number.isNaN(Date.parse(raw))) return '未知'
  return raw.replace('T', ' ').slice(0, 16)
}

export function ObservationRadar({ summary, view, change }: {
  summary: RoundSummary | null; view: typeof initialView; change: (next: typeof initialView) => void
}) {
  const options = [
    ['ALL', '全部库存', null], ['ROUND', '本轮观察', summary?.observed], ['NEW', '新发现', summary?.newCount],
    ['CHANGED', '有变化', summary?.changed], ['UNKNOWN', '状态待核实', summary?.uncertain],
    ['CLOSED', '已关闭', summary?.closed], ['REPEAT', '再次见到', summary?.repeated], ['REPOST', '疑似重发', summary?.reposts],
    ['ACTION', '操作待核实', summary?.actions],
  ] as const
  const select = 'min-h-9 min-w-0 max-w-full rounded-lg border bg-background px-2 text-xs text-foreground'
  return <section className="min-w-0 space-y-3 rounded-xl border bg-card/80 p-4" aria-label="岗位变化雷达">
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h2 className="flex items-center gap-2 text-sm font-semibold"><Radar className="size-4 text-primary" aria-hidden />岗位变化雷达</h2>
      <div className="flex min-w-0 max-w-full flex-wrap gap-2">
        <select className={select} aria-label="观察轮次" value={view.roundId}
          onChange={e => change({ ...view, roundId: e.target.value, radar: view.radar === 'ALL' ? 'ROUND' : view.radar })}>
          <option value="">最近一轮</option>
          {summary?.recent?.map(row => <option key={row.id} value={row.id}>第 {row.id} 轮 · {stamp(row.startedAt)}</option>)}
        </select>
        <select className={select} aria-label="招聘信号" value={view.signal} onChange={e => change({ ...view, signal: e.target.value })}>
          <option value="ALL">全部信号</option><option value="ACTIVE">近 7 天有活跃依据</option>
          <option value="BLOCKED">命中本机黑名单</option><option value="OUTSOURCE">疑似外包</option>
          <option value="CLEAR">隐藏黑名单与疑似外包</option>
        </select>
        <select className={select} aria-label="候选排序" value={view.sort} onChange={e => change({ ...view, sort: e.target.value })}>
          <option value="SCORE">匹配分优先</option><option value="SEEN">最近观察优先</option><option value="HR">HR 活跃时效优先</option>
        </select>
      </div>
    </div>
    <div className="flex flex-wrap gap-1.5">
      {options.map(([key, label, count]) => <button key={key} type="button" aria-pressed={view.radar === key}
        className="min-h-8 rounded-lg border px-2.5 text-xs hover:border-primary aria-pressed:border-primary/60 aria-pressed:bg-primary/10 aria-pressed:font-semibold aria-pressed:text-primary"
        onClick={() => { if (view.radar !== key) change({ ...view, radar: key, roundId: key === 'ALL' ? '' : view.roundId }) }}>
        {label}{count != null && <span className="ml-1.5 tabular-nums">{count}</span>}
      </button>)}
    </div>
    <p className="text-xs leading-5 text-muted-foreground">{summary?.id
      ? `第 ${summary.id} 轮 · 全平台去重计数，列表再按下方条件筛选。变化含复开，疑似重发和操作可与其他标签重叠。`
      : summary ? '还没有观察轮次。历史库存不算新发现。' : '暂时没有轮次数据，不能据此判断是否有新岗位。'}
      {view.roundId && ' 历史轮次仅还原变化记录，投递资格和岗位卡使用当前值。'}
      {view.sort === 'HR' && ' 基于采集时间和平台原文估算，未知排后，不代表当前在线。'}</p>
  </section>
}

export function ObservationDetail({ item }: { item: CandidateItem }) {
  const fact = item.radar
  if (!fact) return null
  return <div className="space-y-1 text-xs leading-5 text-muted-foreground [overflow-wrap:anywhere]">
    <div className="flex flex-wrap items-baseline gap-x-3">
      <strong className="text-primary">第 {fact.roundId} 轮 · {kindLabels[fact.kind]}</strong>
      <span>首见 {stamp(item.createdAt)}</span><span>观察 {stamp(fact.observedAt)}</span>
      {item.platform === 'boss' && <span>最近明确在招 {stamp(fact.lastOpenAt)}</span>}
    </div>
    {fact.repostOf && <p>疑似重发 · 与更早的 #{fact.repostOf} 同平台、公司、岗位和地点，来源编号不同，未合并。</p>}
    {fact.previousSalary && <p>薪资：<del>{fact.previousSalary}</del> → <strong className="text-foreground">{fact.recordedSalary || item.salary}</strong></p>}
    {fact.previousJd && <details>
      <summary className="cursor-pointer font-medium text-primary">对照本轮 JD 变化</summary>
      <div className="mt-2 grid min-w-0 gap-2 sm:grid-cols-2">
        {[['上次记录', fact.previousJd], ['本次记录', fact.recordedJd || item.jdSummary]].map(([label, text]) =>
          <div key={label} className="min-w-0 rounded-lg bg-muted/60 p-3"><strong>{label}</strong>
            <p className="mt-1 max-h-52 overflow-auto whitespace-pre-wrap text-foreground">{text}</p></div>)}
      </div>
    </details>}
  </div>
}
