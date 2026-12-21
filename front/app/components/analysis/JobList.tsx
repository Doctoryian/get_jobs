import { useRef, useState } from 'react'
import { ChevronLeft, ChevronRight, ExternalLink, Rows3 } from 'lucide-react'
import { CopyButton, Dialog } from '@/app/workspace/ui'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import type { AnalysisRow } from '@/lib/delivery-analytics'
import type { JobPage } from './load'
import styles from './analysis.module.css'

const detailFields: [string, keyof AnalysisRow][] = [
  ['岗位', 'title'], ['公司', 'company'], ['投递状态', 'status'], ['招聘状态', 'recruiting'],
  ['薪资', 'salary'], ['地点', 'location'], ['经验', 'experience'], ['学历', 'degree'], ['HR', 'hr'],
  ['HR 职位', 'hrTitle'], ['HR 活跃', 'hrActivity'], ['行业', 'industry'], ['公司规模', 'scale'],
  ['融资阶段', 'financing'], ['公司地址', 'address'], ['发布时间', 'published'], ['收录时间', 'created'],
  ['公司介绍', 'about'], ['岗位描述', 'description'], ['岗位链接', 'url'],
]

function JobDetails({ row, close }: { row: AnalysisRow; close: () => void }) {
  const [feedback, setFeedback] = useState('')
  const input = useRef<HTMLTextAreaElement>(null)
  const fields = detailFields.filter(([, key]) => !!row[key])
  const text = fields.map(([label, key]) => label + '：' + row[key]).join('\n')
  return <Dialog title="岗位详情" onClose={close} wide>
    <div className="space-y-4">
      <dl className={styles.details}>
        {fields.map(([label, key]) => <div key={key} className={['description', 'about', 'url'].includes(key) ? 'col-span-full' : ''}>
          <dt>{label}</dt><dd>{key === 'url' ? <a href={row.url} target="_blank" rel="noopener noreferrer"
            className="inline-flex items-center gap-1 text-primary underline">打开原岗位 <ExternalLink size={13} /></a> : row[key]}</dd>
        </div>)}
      </dl>
      <details className="text-sm">
        <summary className="cursor-pointer text-primary">选择或复制岗位原文</summary>
        <textarea aria-label="岗位原文" ref={input} className="my-2 min-h-40 w-full rounded-xl border bg-background p-3 text-sm" readOnly value={text} />
        <div className="flex flex-wrap gap-2">
          <Button type="button" variant="outline" onClick={() => input.current?.select()}>全选</Button>
          <CopyButton text={text} label="复制全文" notify={setFeedback} />
        </div>
        <p role="status" className="mt-1 text-xs text-muted-foreground">{feedback}</p>
      </details>
    </div>
  </Dialog>
}

export default function JobList({ data, changePage }: { data: JobPage; changePage: (page: number, size: number) => void }) {
  const { rows, total, page, size } = data
  const [detail, setDetail] = useState<AnalysisRow>()
  const [jump, setJump] = useState(String(page))
  const [limit, setLimit] = useState(String(size))
  const pages = Math.max(1, Math.ceil(total / size))
  return <Card className={styles.jobs}>
    <div className={styles.heading}>
      <h3 className={styles.title}><Rows3 size={17} aria-hidden="true" />岗位列表</h3>
      <span className="text-xs text-muted-foreground">共 {total.toLocaleString('zh-CN')} 个岗位 · 第 {page} / {pages} 页</span>
    </div>
    {rows.length ? <ul className={styles.rows}>
      {rows.map((row, index) => <li key={index}>
        <button type="button" onClick={() => setDetail(row)} aria-label={'查看岗位详情：' + row.title + ' · ' + row.company}>
          <span className={styles.company}><b>{row.title || '未注明岗位'}</b><span>{row.company || '未注明公司'}</span></span>
          <span className={styles.conditions}>
            <span>{[row.location, row.experience, row.degree].filter(Boolean).join(' · ') || '未注明要求'}</span>
            <span>{[row.hr, row.hrActivity, row.recruiting].filter(Boolean).join(' · ') || row.created.slice(0, 10)}</span>
          </span>
          <strong>{row.salary || '薪资未标明'}</strong>
          <span className={styles.status} data-status={row.status}>{row.status || '状态未知'}</span>
        </button>
        {row.url ? <Button asChild variant="ghost" size="icon">
          <a target="_blank" rel="noopener noreferrer" href={row.url} aria-label={'打开原岗位：' + row.title}><ExternalLink /></a>
        </Button> : <span />}
      </li>)}
    </ul> : <p className={styles.empty}>{total ? '本页没有可显示的记录，请翻页或刷新。' : '暂无符合条件的岗位，可调整筛选后重试。'}</p>}
    {total > 0 && <form className={styles.paging} onSubmit={event => {
      event.preventDefault()
      changePage(Number(limit) === size ? Number(jump) : 1, Number(limit))
    }}>
      <Button type="button" size="sm" variant="outline" disabled={page <= 1} onClick={() => changePage(page - 1, size)}><ChevronLeft />上一页</Button>
      <Button type="button" size="sm" variant="outline" disabled={page >= pages} onClick={() => changePage(page + 1, size)}>下一页<ChevronRight /></Button>
      <label htmlFor="analysis-page-size">每页<Input id="analysis-page-size" required type="number" list="analysis-size" min={1} max={1000} value={limit}
        onChange={event => setLimit(event.target.value)} />条</label>
      <datalist id="analysis-size">{[20, 50, 100, 200, 500, 1000].map(n => <option key={n} value={n} />)}</datalist>
      <label htmlFor="analysis-page-jump">跳到<Input id="analysis-page-jump" type="number" required min={1} max={pages} value={jump} onChange={event => setJump(event.target.value)} />页</label>
      <Button type="submit" size="sm" variant="secondary">{Number(limit) !== size ? '从首页查看' : '跳转'}</Button>
    </form>}
    {detail && <JobDetails row={detail} close={() => setDetail(undefined)} />}
  </Card>
}
