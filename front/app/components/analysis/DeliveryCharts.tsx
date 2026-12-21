'use client'

import Link from 'next/link'
import { useEffect, useRef, useState } from 'react'
import { useTheme } from 'next-themes'
import {
  BriefcaseBusiness, ChartColumn, ChartPie, Coins, GraduationCap, Layers, ListFilter, Send, type LucideIcon,
} from 'lucide-react'
import { Card } from '@/components/ui/card'
import { isCount, percentage, statusSlices, type AnalysisPlatform, type AnalysisStats, type Distribution } from '@/lib/delivery-analytics'
import DeliveryAnalyticsHero from '../DeliveryAnalyticsHero'
import styles from './analysis.module.css'

const number = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 })
const format = (n: number) => number.format(n)

function PanelTitle({ icon: Icon, title }: { icon: LucideIcon; title: string }) {
  return <h3 className={styles.title}><Icon size={17} aria-hidden="true" />{title}</h3>
}

function StatusRing({ platform, stats }: { platform: AnalysisPlatform; stats: AnalysisStats }) {
  const canvas = useRef<HTMLCanvasElement>(null)
  const { resolvedTheme } = useTheme()
  const { kpi } = stats
  const slices = statusSlices(platform, kpi)
  const [active, setActive] = useState<string>()
  const selected = slices.find(row => row.name === active)
  useEffect(() => {
    const el = canvas.current
    if (!el) return
    const ctx = el.getContext('2d')
    if (!ctx) return
    // next-themes updates the root class in its own effect. Read the palette after that commit.
    const frame = requestAnimationFrame(() => {
      const palette = getComputedStyle(el)
      const rows = statusSlices(platform, kpi)
      ctx.clearRect(0, 0, el.width, el.height)
      let start = -Math.PI / 2
      function arc(color: string, end: number, gap: number, width: number) {
        if (!ctx) return
        ctx.beginPath()
        ctx.strokeStyle = palette.getPropertyValue(color).trim()
        ctx.lineWidth = width
        ctx.arc(180, 180, 150, start + gap, end - gap)
        ctx.stroke()
      }
      if (!kpi.total) arc('--analysis-empty', start + 2 * Math.PI, 0, 32)
      for (const row of rows) {
        if (!row.value) continue
        const angle = 2 * Math.PI * row.value / kpi.total
        const gap = row.value === kpi.total ? 0 : Math.min(.014, angle / 5)
        arc(row.color.slice(4, -1), start + angle, gap, active === row.name ? 47 : 36)
        start += angle
      }
    })
    return () => cancelAnimationFrame(frame)
  }, [kpi, platform, resolvedTheme, active])

  return <Card className={styles.chart}>
    <PanelTitle icon={ChartPie} title="投递状态" />
    <div className={styles.ringLayout}>
      <div className={styles.ring}>
        <canvas role="img" aria-label="投递状态分布，明细见图例" ref={canvas} width={360} height={360} />
        <div><b>{selected ? percentage(selected.value, kpi.total) : format(kpi.total)}</b>
          <span>{selected ? selected.name : '岗位总数'}</span></div>
      </div>
      <ul className={styles.legend}>
        {slices.map(row => <li key={row.name} onMouseEnter={() => setActive(row.name)} onMouseLeave={() => setActive(undefined)}>
          <i style={{ background: row.color }} aria-hidden="true" />{row.name}
          <b>{format(row.value)}</b><span>{percentage(row.value, kpi.total)}</span>
        </li>)}
      </ul>
    </div>
    <p className={styles.footnote}>{kpi.total ? '按本机状态统计，已投递不代表对方已收件或回复。' : '暂无岗位，完成抓岗预览后可刷新查看。'}
      <Link href="/#outcomes" prefetch={false} className="ml-1 font-medium text-primary hover:underline">查看本人登记的回复与面试 →</Link>
    </p>
  </Card>
}

function SalaryChart({ buckets }: { buckets: AnalysisStats['charts']['salaryBuckets'] }) {
  const peak = Math.max(0, ...buckets.map(item => item.value))
  const sum = buckets.reduce((n, item) => n + item.value, 0)
  return <Card className={styles.chart}>
    <div className={styles.heading}>
      <PanelTitle icon={ChartColumn} title="月薪分布" />
      {!!sum && <span className={styles.tag}>{format(sum)} 个有效样本</span>}
    </div>
    {!peak ? <div className={styles.empty}>暂无可换算的月薪</div> :
      <ol className={styles.columns} aria-label="各月薪区间的岗位数">
        {buckets.map(({ bucket, value }) => <li key={bucket}>
          <div>
            <div data-peak={value === peak} style={{ height: value / peak * 100 + '%' }}>
              <strong>{format(value)}</strong>
            </div>
          </div>
          <span>{bucket.replace('>=', '≥')}</span>
        </li>)}
      </ol>}
    <p className={styles.footnote}>按月薪中点分组，年薪除以 12；不计额外薪数、面议和日薪。</p>
  </Card>
}

const dimensions = {
  byIndustry: '行业', byCompany: '公司', byCity: '城市', byExperience: '经验', byDegree: '学历', hrActivity: 'HR 活跃',
}
type Dimension = keyof typeof dimensions

function Ranks({ title, icon, charts, choices }: {
  title: string; icon: LucideIcon; charts: AnalysisStats['charts']; choices: Dimension[]
}) {
  const [choice, setKey] = useState(choices[0])
  const key = choices.includes(choice) ? choice : choices[0]
  const [more, setMore] = useState(false)
  const rows: Distribution[] = (charts[key] ?? []).filter(row => isCount(row.value) && row.value > 0)
    .sort((a, b) => b.value - a.value)
  return <Card className={styles.chart}>
    <div className={styles.heading}>
      <PanelTitle icon={icon} title={title} />
      <fieldset className={styles.switcher} aria-label={title + '维度'}>
        {choices.map(item => <button type="button" key={item} aria-pressed={key === item}
          onClick={() => { setKey(item); setMore(false) }}>{dimensions[item]}</button>)}
      </fieldset>
    </div>
    {rows.length ? <ol className={styles.ranks} aria-label={dimensions[key] + '岗位数'}>
      {rows.slice(0, more ? rows.length : 5).map(({ name, value }, i) => <li key={i}>
        <span title={name || '未标明'}>{name || '未标明'}</span>
        <div aria-hidden="true"><div style={{ width: value / rows[0].value * 100 + '%' }} /></div>
        <strong>{format(value)}</strong>
      </li>)}
    </ol> : <div className={styles.empty}>暂无{dimensions[key]}数据</div>}
    {key === 'hrActivity' && <p className={styles.footnote}>按采集时的活跃状态统计，不代表当前在线。</p>}
    {rows.length > 5 && <button type="button" className={styles.more} aria-expanded={more} onClick={() => setMore(!more)}>
      {more ? '收起' : '展开 ' + rows.length + ' 项'}{dimensions[key]}
    </button>}
  </Card>
}

export default function DeliveryCharts({ platform, stats }: { platform: AnalysisPlatform; stats: AnalysisStats }) {
  const { kpi, charts } = stats
  const salary = kpi.avgMonthlyK
  const samples = charts.salaryBuckets.reduce((sum, item) => sum + item.value, 0)
  return <>
    <DeliveryAnalyticsHero label="投递概览" metrics={[
      { title: '收录岗位', icon: BriefcaseBusiness, value: format(kpi.total), hint: '当前筛选范围' },
      { title: '已投递', icon: Send, value: format(kpi.delivered), hint: kpi.total ? '占岗位数 ' + percentage(kpi.delivered, kpi.total) : '暂无投递占比' },
      { title: '未投递', icon: ListFilter, value: format(kpi.pending), hint: kpi.total ? '占岗位数 ' + percentage(kpi.pending, kpi.total) : '暂无未投占比' },
      { title: '平均月薪', icon: Coins, value: salary != null && Number.isFinite(salary) && salary > 0 ? format(salary) + 'K' : '—',
        hint: samples ? format(samples) + ' 个薪资样本' : '区间中点均值' },
    ]} />
    <div className={styles.charts}>
      <StatusRing stats={stats} platform={platform} />
      <SalaryChart buckets={charts.salaryBuckets} />
      <Ranks charts={charts} choices={platform === 'zhilian' ? ['byCity', 'byCompany'] : ['byIndustry', 'byCompany', 'byCity']}
        icon={Layers} title="岗位来源" />
      <Ranks charts={charts} choices={platform === 'boss' && charts.hrActivity?.length ? ['byExperience', 'byDegree', 'hrActivity'] : ['byExperience', 'byDegree']}
        icon={GraduationCap} title="招聘画像" />
    </div>
  </>
}
