'use client'

import { useEffect, useRef, useState } from 'react'
import { ChartNoAxesCombined, Download, RefreshCw, RotateCcw, Search, SlidersHorizontal } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { analysisFilters, analysisQuery, analysisStatuses, filterIssue, type AnalysisFilters, type AnalysisPlatform, type AnalysisStats } from '@/lib/delivery-analytics'
import PageHeader from '../PageHeader'
import { AnalysisBatchLink } from '../SelectedDeliveryPanel'
import DeliveryCharts from './DeliveryCharts'
import JobList from './JobList'
import { exportAnalysis, getPage, getStats, type JobPage, type Selection } from './load'
import styles from './analysis.module.css'

const titles = { boss: 'Boss 投递分析', '51job': '51job 投递分析', liepin: '猎聘投递分析', zhilian: '智联 投递分析' }
const advanced = [
  ['location', '城市', '如：深圳'], ['experience', '经验', '如：3-5年'], ['degree', '学历', '如：本科'],
  ['minK', '最低月薪 (K)', '不限'], ['maxK', '最高月薪 (K)', '不限'],
] as const

function failure(error: unknown) {
  return error instanceof Error && !(error instanceof TypeError || error instanceof SyntaxError)
    ? error.message : '暂时无法读取本机数据，请检查连接后重试。'
}

function Filters({ scope, apply, exportRows, canExport, exporting, feedback }: {
  scope: Selection; apply: (filters: AnalysisFilters) => void
  exportRows: () => void; canExport: boolean; exporting: boolean; feedback: string
}) {
  const { platform, filters } = scope
  const [draft, setDraft] = useState(filters)
  const [open, setOpen] = useState(false)
  const issue = filterIssue(draft)
  const dirty = analysisQuery(platform, draft).toString() !== analysisQuery(platform, filters).toString()
  const advancedValues = advanced.flatMap(([key, label]) => draft[key].trim() ? [label + '：' + draft[key].trim()] : [])
  if (draft.filterHeadhunter) advancedValues.push('过滤猎头岗位')
  function toggle(status: string) {
    const statuses = draft.statuses.includes(status) ? draft.statuses.filter(item => item !== status) : [...draft.statuses, status]
    setDraft({ ...draft, statuses })
  }
  return <Card className={styles.filters}>
    <form onSubmit={event => { event.preventDefault(); if (!issue && !exporting) apply(draft) }}>
      <div className={styles.toolbar}>
        <div className={styles.search}>
          <Search size={16} aria-hidden="true" />
          <Input type="search" aria-label="搜索岗位" placeholder={platform === 'zhilian' ? '搜索岗位、公司' : '搜索岗位、公司或 HR'}
            value={draft.keyword} onChange={event => setDraft({ ...draft, keyword: event.target.value })} />
        </div>
        <Button type="button" variant="outline" aria-expanded={open} onClick={() => setOpen(!open)}>
          <SlidersHorizontal />更多筛选{advancedValues.length ? ' · ' + advancedValues.length : ''}
        </Button>
        <Button type="submit" disabled={!!issue || exporting}>应用筛选</Button>
        <span className={styles.spacer} />
        <Button type="button" variant="outline" aria-label="刷新数据" title="重新读取本机记录" disabled={dirty || exporting}
          onClick={() => apply(filters)}><RefreshCw />刷新</Button>
        <Button type="button" variant="outline" disabled={dirty || !canExport || exporting} onClick={exportRows}>
          <Download />{exporting ? '正在导出…' : '导出 CSV'}
        </Button>
      </div>
      <fieldset className={styles.chips} aria-label="投递状态筛选">
        <button type="button" aria-pressed={!draft.statuses.length} onClick={() => setDraft({ ...draft, statuses: [] })}>全部状态</button>
        {analysisStatuses(platform).map(name => <button key={name} type="button" aria-pressed={draft.statuses.includes(name)}
          onClick={() => toggle(name)}>{name}</button>)}
        {(dirty || analysisQuery(platform, filters).size > 0) && <button type="button" className={styles.reset} disabled={exporting}
          onClick={() => { setDraft(analysisFilters); apply(analysisFilters) }}><RotateCcw size={13} />重置</button>}
      </fieldset>
      {open ? <div className={styles.advanced}>
        {advanced.map(([key, label, placeholder]) => <label key={key} htmlFor={'analysis-filter-' + key}>{label}
          <Input id={'analysis-filter-' + key} value={draft[key]} placeholder={placeholder} inputMode={key.endsWith('K') ? 'decimal' : 'text'}
            list={key === 'degree' || key === 'experience' ? 'analysis-' + key : undefined}
            onChange={event => setDraft({ ...draft, [key]: event.target.value })} />
        </label>)}
        <datalist id="analysis-degree">{['大专', '本科', '硕士', '博士'].map(value => <option key={value} value={value} />)}</datalist>
        <datalist id="analysis-experience">{['应届', '1-3年', '3-5年', '5-10年', '10年以上'].map(value => <option key={value} value={value} />)}</datalist>
        {platform === 'boss' && <label className={styles.check}><input type="checkbox" checked={draft.filterHeadhunter}
          onChange={event => setDraft({ ...draft, filterHeadhunter: event.target.checked })} />过滤猎头岗位</label>}
      </div> : advancedValues.length > 0 && <p className="mt-2 break-words text-xs text-muted-foreground">{advancedValues.join(' · ')}</p>}
      {issue ? <p role="alert" className={styles.error}>{issue}</p> :
        (dirty || feedback) && <p role="status" className="mt-2 text-xs text-primary">{dirty ? '条件有改动，应用筛选后更新图表、列表和导出范围。' : feedback}</p>}
    </form>
  </Card>
}

export default function PlatformAnalytics({ platform, showHeader }: { platform: AnalysisPlatform; showHeader: boolean }) {
  const [scope, setScope] = useState<Selection>({ platform, filters: analysisFilters })
  const [paging, setPaging] = useState({ page: 1, size: 20 })
  const [summary, setSummary] = useState<{ stats?: AnalysisStats; error?: string }>({})
  const [list, setList] = useState<{ data?: JobPage; error?: string }>({})
  const [feedback, setFeedback] = useState('')
  const [exporting, setExporting] = useState(false)
  const download = useRef<AbortController | null>(null)
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    getStats(scope, signal).then(stats => {
      if (!signal.aborted) setSummary({ stats })
    }).catch(error => { if (!signal.aborted) setSummary({ error: failure(error) }) })
    return () => { controller.abort(); download.current?.abort() }
  }, [scope])
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    getPage(scope, paging.page, paging.size, signal).then(data => {
      if (!signal.aborted) setList({ data })
    }).catch(error => { if (!signal.aborted) setList({ error: failure(error) }) })
    return () => controller.abort()
  }, [scope, paging])
  function changePage(page: number, size: number) {
    setList({})
    setPaging({ page, size })
  }
  function apply(filters: AnalysisFilters) {
    setFeedback('')
    setSummary({})
    setScope({ platform, filters })
    changePage(1, paging.size)
  }
  async function exportRows() {
    if (!list.data || exporting) return
    const controller = new AbortController()
    download.current = controller
    setExporting(true)
    setFeedback('')
    try {
      const count = await exportAnalysis(scope, list.data.total, controller.signal)
      setFeedback('已生成 ' + count + ' 个岗位的 CSV 文件。')
    } catch (error) {
      if (!controller.signal.aborted) setFeedback('没有导出。' + failure(error))
    } finally {
      if (!controller.signal.aborted) setExporting(false)
    }
  }
  const inconsistent = list.data && summary.stats && list.data.total !== summary.stats.kpi.total
  return <section className={styles.dashboard} aria-label="投递分析">
    {showHeader && <PageHeader icon={<ChartNoAxesCombined size={25} />} title={titles[platform]}
      subtitle="分析本机收录的岗位，按状态、薪资和招聘要求查看明细。" />}
    <AnalysisBatchLink platform={platform} refreshKey={scope} />
    <Filters scope={scope} apply={apply} exportRows={exportRows} canExport={!!list.data?.total && !inconsistent}
      exporting={exporting} feedback={feedback} />
    {inconsistent && <p role="alert" className={styles.error}>记录已变化，统计与列表数量不同，请刷新后再导出。</p>}
    {summary.error ? <p role="alert" className={styles.error}>统计：{summary.error}</p> :
      summary.stats ? <DeliveryCharts stats={summary.stats} platform={platform} /> :
        <Card className="p-6 text-sm text-muted-foreground" role="status">正在读取投递统计…</Card>}
    {list.error ? <p role="alert" className={styles.error}>岗位列表：{list.error}</p> :
      list.data ? <JobList data={list.data} changePage={changePage} /> :
        <Card className="p-6 text-sm text-muted-foreground" role="status">正在读取岗位列表…</Card>}
  </section>
}
