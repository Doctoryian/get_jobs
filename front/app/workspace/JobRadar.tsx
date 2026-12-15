'use client'

import { useMemo, useState, type FormEvent } from 'react'
import { ArrowDownToLine, ArrowRight, Bookmark, BriefcaseBusiness, Building2, CircleHelp, GitCompareArrows, MapPin, Plus, Radar, Search, SlidersHorizontal, X } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { indexCrossSourceApplications, indexRejectedCompanyRoles } from '@/lib/cross-source'
import { canSkipRejectedRole } from '@/lib/role-family'
import {
  APPLICATION_SIGNALS, DEFAULT_FILTERS, JOB_STAGES, LIMITS, ORDER, SOURCES, WORKPLACES,
  filterJobs, isUnreviewedOpportunity, jobApplicationSignal, manualApplicationSignals, matchJob, setJobStage,
  type ApplicationSignal, type Filters, type Job,
} from '@/lib/workspace'
import { Checkbox, Dialog, Empty, Message, SelectField, TextField, errorText, uuid, type Desk } from './ui'
import { PageHelpTip } from './UsageGuide'

const ALL = { any: '不限' }
const PAGE_SIZE = 12
type Focus = 'all' | 'opportunities' | 'cross-source'

export function FitPill({ fit }: { fit: ReturnType<typeof matchJob> }) {
  if (!fit.checks.length) return null
  const tone = fit.missed ? 'ws-pill-warm' : fit.met ? 'ws-pill-green' : ''
  return <span className={'ws-pill ' + tone}>{fit.met}/{fit.checks.length} 条偏好符合{fit.unknown > 0 ? ' · ' + fit.unknown + ' 待核实' : ''}</span>
}

export function ApplicationSignalPill({ signal }: { signal?: ApplicationSignal }) {
  return signal ? <span className={`ws-pill${signal === 'confirmed' ? ' ws-pill-green' : signal === 'review' ? ' ws-pill-warm' : ''}`}>
    {APPLICATION_SIGNALS[signal]}
  </span> : null
}

export function JobRadar({ desk, compare, onCompare, onCompareView, open, add, importJobs, preferences, startDemo }: {
  desk: Desk; compare: string[]; onCompare: (id: string) => void; onCompareView: () => void; open: (id: string) => void
  add: () => void; importJobs: () => void; preferences: () => void; startDemo: () => void
}) {
  const { data } = desk
  const [draft, setDraft] = useState(data.filters)
  const [extra, setExtra] = useState(false)
  const [limit, setLimit] = useState(PAGE_SIZE)
  const [preset, setPreset] = useState(false)
  const [focus, setFocus] = useState<Focus>('all')
  const [error, setError] = useState('')
  const matched = useMemo(() => filterJobs(data.jobs, data.filters, data.preferences), [data.jobs, data.filters, data.preferences])
  const attempts = useMemo(() => manualApplicationSignals(data.manualActions ?? []), [data.manualActions])
  const crossSource = useMemo(() => indexCrossSourceApplications(data.jobs, attempts), [data.jobs, attempts])
  const rejectedRoles = useMemo(() => indexRejectedCompanyRoles(data.jobs), [data.jobs])
  const found = focus === 'opportunities'
    ? matched.filter(job => isUnreviewedOpportunity(job, jobApplicationSignal(job, attempts.get(job.id))) && rejectedRoles(job).length === 0)
    : focus === 'cross-source' ? matched.filter(job => crossSource(job).length > 0) : matched
  const isFilter = (Object.keys(DEFAULT_FILTERS) as (keyof Filters)[]).some(k => data.filters[k] !== DEFAULT_FILTERS[k])

  function toggleFocus(next: Focus) { setFocus(before => before === next ? 'all' : next); setLimit(PAGE_SIZE) }

  function set<T extends keyof Filters>(key: T, value: Filters[T]) { setDraft(before => ({ ...before, [key]: value })) }
  function apply(filters: Filters) {
    try {
      desk.change(before => ({ ...before, filters }))
      setDraft(filters); setLimit(PAGE_SIZE); setError('')
    } catch (e) { setError(errorText(e)) }
  }
  function updateSaved(job: Job) {
    try {
      const stage = job.stage === 'saved' ? 'inbox' : 'saved'
      desk.change(before => ({ ...before, jobs: before.jobs.map(x => x.id === job.id && ['inbox', 'saved'].includes(x.stage) ? setJobStage(x, stage, desk.today) : x) }))
      desk.notify(stage === 'saved' ? '已加入求职跟进。' : '已取消收藏。')
    } catch (e) { desk.notify(errorText(e), true) }
  }
  function savePreset(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const name = String(new FormData(e.currentTarget).get('name') || '').trim()
    try {
      if (!name) throw new Error('请输入筛选名称。')
      desk.change(before => {
        if (before.searches.some(s => s.name === name)) throw new Error('这个名称已存在，请换一个。')
        if (before.searches.length >= LIMITS.searches) throw new Error('最多保存 16 组筛选，请先整理旧筛选。')
        return { ...before, searches: [...before.searches, { id: uuid(), name, filters: before.filters }] }
      })
      setPreset(false); setError(''); desk.notify('已保存当前筛选。')
    } catch (e) { setError(errorText(e)) }
  }

  return <div className="ws-stack">
    <form className="ws-panel ws-stack" onSubmit={e => { e.preventDefault(); apply(draft) }}>
      <div className="ws-heading"><div><h2>岗位雷达</h2><p>从岗位、公司和职责里定位机会。先筛出值得看的，再逐条比较。</p></div>
        <div className="ws-actions">
          <Button type="button" variant="outline" onClick={preferences}><SlidersHorizontal aria-hidden="true" />求职偏好</Button>
          {!desk.demo && <Button type="button" variant="outline" onClick={importJobs}><ArrowDownToLine aria-hidden="true" />导入本机记录</Button>}
          <Button type="button" onClick={add}><Plus aria-hidden="true" />录入岗位</Button>
        </div>
      </div>
      <div className="ws-search-main">
        <TextField label="搜索岗位、公司或技能" type="search" value={draft.query} maxLength={160}
          onChange={e => set('query', e.target.value)} placeholder="如：后端 Go，多个关键词同时命中" />
        <TextField label="工作地点" placeholder="如：深圳" value={draft.location} maxLength={100} onChange={e => set('location', e.target.value)} />
        <Button type="submit"><Search aria-hidden="true" />筛选</Button>
      </div>
      {extra && <div className="ws-form-grid ws-filter-grid" id="workspace-advanced-filters">
        <TextField label="排除关键词" placeholder="如：外包 实习，空格或顿号分隔" value={draft.exclude} maxLength={160} onChange={e => set('exclude', e.target.value)} />
        <SelectField label="岗位来源" options={{ ...ALL, ...SOURCES }} value={draft.source} onChange={e => set('source', e.target.value as Filters['source'])} />
        <SelectField label="岗位进度" options={{ ...ALL, ...JOB_STAGES }} value={draft.stage} onChange={e => set('stage', e.target.value as Filters['stage'])} />
        <SelectField label="办公方式" options={{ ...ALL, ...WORKPLACES }} value={draft.workplace} onChange={e => set('workplace', e.target.value as Filters['workplace'])} />
        <TextField label="最低月薪下限（K）" type="number" min="0.1" max="99999" step="0.1" placeholder="如：20" value={draft.minimumK} onChange={e => set('minimumK', e.target.value)} />
        <SelectField label="排序方式" options={ORDER} value={draft.order} onChange={e => set('order', e.target.value as Filters['order'])} />
        <Checkbox checked={draft.includeUnknownSalary} onChange={e => set('includeUnknownSalary', e.target.checked)}>筛薪时保留没有可比月薪的岗位</Checkbox>
      </div>}
      {isFilter && <fieldset className="ws-active-chips min-w-0 border-0 p-0" aria-label="当前生效筛选">
        {data.filters.query.trim() && (
          <span className="ws-chip">
            关键词：{data.filters.query.trim()}
            <button type="button" className="ws-chip-x" aria-label="清除筛选：关键词" onClick={() => apply({ ...data.filters, query: '' })}><X size={12} aria-hidden="true" /></button>
          </span>
        )}
        {data.filters.location.trim() && (
          <span className="ws-chip">
            地点：{data.filters.location.trim()}
            <button type="button" className="ws-chip-x" aria-label="清除筛选：地点" onClick={() => apply({ ...data.filters, location: '' })}><X size={12} aria-hidden="true" /></button>
          </span>
        )}
        {data.filters.exclude.trim() && (
          <span className="ws-chip">
            排除：{data.filters.exclude.trim()}
            <button type="button" className="ws-chip-x" aria-label="清除筛选：排除关键词" onClick={() => apply({ ...data.filters, exclude: '' })}><X size={12} aria-hidden="true" /></button>
          </span>
        )}
        {data.filters.minimumK && (
          <span className="ws-chip">
            月薪 ≥ {data.filters.minimumK}K
            <button type="button" className="ws-chip-x" aria-label="清除筛选：最低月薪" onClick={() => apply({ ...data.filters, minimumK: '' })}><X size={12} aria-hidden="true" /></button>
          </span>
        )}
        {data.filters.source !== 'any' && (
          <span className="ws-chip">
            来源：{SOURCES[data.filters.source]}
            <button type="button" className="ws-chip-x" aria-label="清除筛选：来源" onClick={() => apply({ ...data.filters, source: 'any' })}><X size={12} aria-hidden="true" /></button>
          </span>
        )}
        {data.filters.stage !== 'any' && (
          <span className="ws-chip">
            进度：{JOB_STAGES[data.filters.stage]}
            <button type="button" className="ws-chip-x" aria-label="清除筛选：进度" onClick={() => apply({ ...data.filters, stage: 'any' })}><X size={12} aria-hidden="true" /></button>
          </span>
        )}
        {data.filters.workplace !== 'any' && (
          <span className="ws-chip">
            办公：{WORKPLACES[data.filters.workplace]}
            <button type="button" className="ws-chip-x" aria-label="清除筛选：办公方式" onClick={() => apply({ ...data.filters, workplace: 'any' })}><X size={12} aria-hidden="true" /></button>
          </span>
        )}
        {data.filters.includeUnknownSalary && (
          <span className="ws-chip">
            含未知月薪
            <button type="button" className="ws-chip-x" aria-label="清除筛选：含未知月薪" onClick={() => apply({ ...data.filters, includeUnknownSalary: false })}><X size={12} aria-hidden="true" /></button>
          </span>
        )}
      </fieldset>}
      <div className="ws-actions ws-filter-actions">
        <Button type="button" variant="ghost" onClick={() => setExtra(!extra)} aria-expanded={extra} aria-controls="workspace-advanced-filters">
          <SlidersHorizontal aria-hidden="true" />{extra ? '收起高级筛选' : '更多筛选与排序'}
        </Button>
        {isFilter && <>
          <Button type="button" variant="ghost" onClick={() => { setFocus('all'); apply({ ...DEFAULT_FILTERS }) }}>清空筛选</Button>
          <Button type="button" variant="ghost" onClick={() => { setPreset(true); setError('') }}>保存当前筛选</Button>
        </>}
        {data.searches.map(item => <span key={item.id} className="ws-saved-filter">
          <button type="button" onClick={() => apply(item.filters)}>{item.name}</button>
          <button type="button" aria-label={'移除筛选 ' + item.name} onClick={() => {
            try { desk.change(before => ({ ...before, searches: before.searches.filter(x => x.id !== item.id) })) }
            catch (e) { setError(errorText(e)) }
          }}>×</button>
        </span>)}
      </div>
      {!preset && error && <Message error>{error}</Message>}
      <PageHelpTip title="本页操作说明：如何快速筛选与对比岗位" items={[
        '搜索框支持空格分隔多个关键词（需全部命中）；展开「更多筛选与排序」可填排除词（支持空格或顿号，如“外包 实习”）和最低月薪下限。',
        '月薪筛选只按明确标注的月薪区间下限比较；年薪、日薪与面议默认不折算，需查看时勾选「筛薪时保留没有可比月薪的岗位」。',
        '勾选卡片左下角「对比」（最多 3 个）可同屏横向比较；点「录入岗位」可直接粘贴整段 JD 自动提取空白字段。',
      ]} />
    </form>

    {compare.length > 0 && <div className="ws-compare-tray">
      <div><GitCompareArrows size={18} aria-hidden="true" /><span>已选择 {compare.length}/3 个岗位</span></div>
      <Button type="button" size="sm" onClick={onCompareView} disabled={compare.length < 2}>查看对比</Button>
    </div>}
    <div className="ws-heading ws-result-head">
      <div><h2>岗位列表</h2><p aria-live="polite">{found.length} 个结果 · 共收录 {data.jobs.length} 个岗位</p></div>
      <span className="ws-quiet"><CircleHelp size={15} aria-hidden="true" />薪资以原文为准 · {ORDER[data.filters.order]}</span>
    </div>
    {data.jobs.length > 0 && <div className="ws-actions">
      <Button type="button" variant={focus === 'opportunities' ? 'default' : 'outline'} aria-pressed={focus === 'opportunities'}
        onClick={() => toggleFocus('opportunities')}>只看待筛机会</Button>
      <Button type="button" variant={focus === 'cross-source' ? 'default' : 'outline'} aria-pressed={focus === 'cross-source'}
        onClick={() => toggleFocus('cross-source')}>只看有跨渠道线索</Button>
      <p className="ws-muted">{focus === 'cross-source' ? '另一来源有同名岗位投递线索；不会把当前岗位当作已投递。'
        : '待筛机会只按本条记录判断；跨渠道线索需单独核对。'}</p>
    </div>}
    {!found.length && focus !== 'all' && matched.length > 0 && <Empty icon={Radar}
      title={focus === 'cross-source' ? '当前条件下没有跨渠道投递线索' : '当前条件下没有待筛机会'}
      text="原有筛选条件不变，可返回查看所有符合这些条件的岗位。">
      <Button type="button" variant="outline" onClick={() => toggleFocus('all')}>查看当前筛选的全部结果</Button>
    </Empty>}
    {!found.length && matched.length === 0 && <Empty icon={Radar} title={data.jobs.length ? '没有符合条件的岗位' : '从第一个机会开始'}
      text={data.jobs.length ? '可以减少关键词、清除限制，或保留薪资待确认的岗位。' : '手动录入一条职位描述，或导入已经保存在本机的历史岗位。'}>
      {data.jobs.length
        ? <Button type="button" variant="outline" onClick={() => { toggleFocus('all'); apply({ ...DEFAULT_FILTERS }) }}>查看全部岗位</Button>
        : <><Button type="button" onClick={add}><Plus aria-hidden="true" />录入第一个岗位</Button>
          {!desk.demo && <Button type="button" variant="outline" onClick={startDemo}>试用示例工作台</Button>}</>}
    </Empty>}
    <div className="ws-job-grid">
      {found.slice(0, limit).map(job => {
        const checked = compare.includes(job.id)
        const clues = crossSource(job).length
        const rejectedSiblings = job.stage !== 'rejected' && job.stage !== 'closed' ? rejectedRoles(job) : []
        return <article className="ws-job" key={job.id}>
          <div className="ws-job-top">
            <div className="ws-actions" style={{ gap: '.45rem' }}>
              <span className="ws-job-logo"><BriefcaseBusiness size={18} aria-hidden="true" /></span>
              <span className="ws-pill">{SOURCES[job.source]}</span>
            </div>
            <strong className="ws-job-salary">{job.salary || '薪资未注明'}</strong>
          </div>
          <h3><button type="button" className="ws-title-button" onClick={() => open(job.id)}>{job.title}</button></h3>
          <p className="ws-job-company"><Building2 size={15} aria-hidden="true" />{job.company}</p>
          <div className="ws-job-facts">
            <span><MapPin size={14} aria-hidden="true" />{job.location || '地点待确认'}</span>
            {job.workplace !== 'unknown' && <span>{WORKPLACES[job.workplace]}</span>}
          </div>
          <div className="ws-actions ws-job-tags">
            <FitPill fit={matchJob(job, data.preferences)} />
            <span className={'ws-pill' + (job.stage === 'rejected' ? ' ws-pill-red' : '')}>{JOB_STAGES[job.stage]}</span>
            <ApplicationSignalPill signal={jobApplicationSignal(job, attempts.get(job.id))} />
            {job.sourceClosed && <span className="ws-pill ws-pill-warm">平台已关闭</span>}
            {rejectedSiblings.length > 0 && (canSkipRejectedRole(job, data.manualActions)
              ? <span className="ws-pill ws-pill-red">同司同类已被拒 · 建议跳过</span>
              : <span className="ws-pill ws-pill-warm">同司其他岗位已被拒 · 保留跟进</span>)}
            {clues > 0 && <span className="ws-pill ws-pill-warm">其他来源有 {clues} 条投递线索</span>}
          </div>
          {job.description && <p className="ws-clamp ws-muted">{job.description}</p>}
          <div className="ws-job-footer">
            <Checkbox checked={checked} disabled={!checked && compare.length >= 3} onChange={() => onCompare(job.id)} aria-label={'对比 ' + job.title}>对比</Checkbox>
            {!job.sourceClosed && ['inbox', 'saved'].includes(job.stage) && <Button type="button" variant="ghost" size="sm" aria-pressed={job.stage === 'saved'} onClick={() => updateSaved(job)}>
              <Bookmark aria-hidden="true" />{job.stage === 'saved' ? '已收藏' : '收藏'}
            </Button>}
            <Button type="button" variant="ghost" size="sm" className="ws-details-button" onClick={() => open(job.id)} aria-label={'查看 ' + job.title}>详情<ArrowRight aria-hidden="true" /></Button>
          </div>
        </article>
      })}
    </div>
    {found.length > limit && <div className="ws-center"><Button type="button" variant="outline" onClick={() => setLimit(limit + PAGE_SIZE)}>再看 {Math.min(PAGE_SIZE, found.length - limit)} 个岗位</Button></div>}
    {preset && <Dialog title="保存筛选" subtitle="保存当前已应用的条件，下次一键恢复。" onClose={() => { setPreset(false); setError('') }}>
      <form className="ws-stack" onSubmit={savePreset}>
        <TextField label="筛选名称" name="name" maxLength={60} required placeholder="如：深圳后端 20K+" />
        {error && <Message error>{error}</Message>}
        <div className="ws-actions"><Button type="submit">保存筛选</Button></div>
      </form>
    </Dialog>}
  </div>
}

export function CompareJobs({ jobs, desk, open, remove, close }: { jobs: Job[]; desk: Desk; open: (id: string) => void; remove: (id: string) => void; close: () => void }) {
  const attempts = manualApplicationSignals(desk.data.manualActions ?? [])
  return <Dialog title="岗位对比" subtitle="把薪资、地点、要求和不确定项放在一起看。不用在多个网页之间来回切换。" onClose={close} wide>
    <div className="ws-compare-grid">
      {jobs.map(job => <article key={job.id} className="ws-panel ws-stack">
        <div><h3>{job.title}</h3><p className="ws-muted">{job.company}</p></div>
        <dl className="ws-compare-facts">
          <dt>薪资原文</dt><dd>{job.salary || '未注明'}</dd>
          <dt>地点</dt><dd>{job.location || '未注明'}</dd>
          <dt>办公方式</dt><dd>{WORKPLACES[job.workplace]}</dd>
          <dt>经验 / 学历</dt><dd>{job.experience || '未注明'} / {job.degree || '未注明'}</dd>
          <dt>技能</dt><dd>{job.skills || '未注明'}</dd>
          <dt>进度</dt><dd>{JOB_STAGES[job.stage]}{job.sourceClosed && ' · 平台已关闭'}</dd>
        </dl>
        <div className="ws-actions">
          <FitPill fit={matchJob(job, desk.data.preferences)} />
          <ApplicationSignalPill signal={jobApplicationSignal(job, attempts.get(job.id))} />
        </div>
        <div className="ws-actions"><Button type="button" size="sm" onClick={() => open(job.id)}>查看岗位</Button>
          <Button type="button" size="sm" variant="ghost" onClick={() => remove(job.id)}>移出对比</Button></div>
      </article>)}
    </div>
    {!jobs.length && <p className="ws-muted">没有待对比的岗位。返回列表重新选择。</p>}
  </Dialog>
}
