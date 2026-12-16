'use client'

import { useMemo, useState } from 'react'
import { Award, Calculator, Clock, Plus, Scale, Trash2 } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { evaluateOffer, parseOfferSalaryHint, type OfferItem, type OfferRiskLevel } from '@/lib/offer-calc'
import type { Job } from '@/lib/workspace'

const RISK_OPTIONS: Array<{ value: OfferRiskLevel; label: string; badge: string }> = [
  { value: 'LOW', label: '低风险', badge: 'ws-pill ws-pill-green' },
  { value: 'MEDIUM', label: '需核实', badge: 'ws-pill ws-pill-warm' },
  { value: 'HIGH', label: '高风险', badge: 'ws-pill ws-pill-red' },
  { value: 'UNKNOWN', label: '待评估', badge: 'ws-pill' },
]

function makeBlankOffer(index: number): OfferItem {
  return {
    id: `offer-${Date.now()}-${index}`,
    company: `备选公司 ${index}`,
    role: '目标岗位',
    monthlyK: 22,
    months: 14,
    annualBonusW: 0,
    equityAnnualW: 0,
    housingFundPct: 12,
    commuteMinutesOneWay: 35,
    workHoursPerDay: 9,
    workDaysPerYear: 250,
    riskLevel: 'UNKNOWN',
    note: '',
  }
}

function makeOfferFromJob(job: Job): OfferItem {
  const hint = parseOfferSalaryHint(job.salary)
  return {
    id: `offer-job-${job.id}`,
    company: job.company,
    role: job.title,
    monthlyK: hint.monthlyK,
    months: hint.months,
    annualBonusW: 0,
    equityAnnualW: 0,
    housingFundPct: 12,
    commuteMinutesOneWay: job.workplace === 'remote' ? 0 : 40,
    workHoursPerDay: 9,
    workDaysPerYear: 250,
    riskLevel: 'UNKNOWN',
    note: job.salary ? `岗位原标薪资：${job.salary}` : '',
  }
}

export function OfferComparator({ jobs }: { jobs: Job[] }) {
  const offerStageJobs = useMemo(
    () => jobs.filter(j => j.stage === 'offer' || j.stage === 'interview'),
    [jobs],
  )
  const [open, setOpen] = useState(false)
  const [offers, setOffers] = useState<OfferItem[]>(() => {
    const initial = jobs.filter(j => j.stage === 'offer').slice(0, 2).map(makeOfferFromJob)
    return initial.length >= 2
      ? initial
      : initial.length === 1
        ? [...initial, makeBlankOffer(2)]
        : [makeBlankOffer(1), makeBlankOffer(2)]
  })
  const [selectedImportId, setSelectedImportId] = useState('')

  const evaluated = useMemo(
    () => offers.map(item => ({ item, metrics: evaluateOffer(item) })),
    [offers],
  )

  const bestTotalId = useMemo(() => {
    if (evaluated.length < 2) return ''
    return [...evaluated].sort((a, b) => b.metrics.annualComprehensiveW - a.metrics.annualComprehensiveW)[0]?.item.id ?? ''
  }, [evaluated])

  const bestHourlyId = useMemo(() => {
    if (evaluated.length < 2) return ''
    return [...evaluated].sort((a, b) => b.metrics.effectiveHourlyYuan - a.metrics.effectiveHourlyYuan)[0]?.item.id ?? ''
  }, [evaluated])

  const updateOffer = <K extends keyof OfferItem>(id: string, key: K, value: OfferItem[K]) => {
    setOffers(prev => prev.map(row => (row.id === id ? { ...row, [key]: value } : row)))
  }

  const addBlank = () => {
    if (offers.length >= 4) return
    setOffers(prev => [...prev, makeBlankOffer(prev.length + 1)])
  }

  const importJob = () => {
    if (!selectedImportId || offers.length >= 4) return
    const target = jobs.find(j => j.id === selectedImportId)
    if (!target) return
    const built = makeOfferFromJob(target)
    setOffers(prev => {
      if (prev.some(o => o.id === built.id)) return prev
      return [...prev, built].slice(0, 4)
    })
    setSelectedImportId('')
  }

  const removeOffer = (id: string) => {
    setOffers(prev => (prev.length <= 1 ? prev : prev.filter(o => o.id !== id)))
  }

  return (
    <section className="ws-panel ws-stack" aria-label="Offer 横向对比与时薪计算器">
      <div className="ws-heading">
        <div>
          <h3><Scale size={18} aria-hidden="true" />Offer 横向对比与等效时薪计算器</h3>
          <p className="ws-muted">纯本机即时测算年现金、双边公积金、含股总包，并折算工时与单程通勤算出真实等效时薪（最多同时对比 4 份）。</p>
        </div>
        <Button type="button" variant="outline" onClick={() => setOpen(v => !v)} aria-expanded={open}>
          <Calculator size={15} aria-hidden="true" />
          {open ? '收起 Offer 对比器' : `打开 Offer 对比器${offerStageJobs.length > 0 ? `（含 ${offerStageJobs.length} 个面试/Offer 岗）` : ''}`}
        </Button>
      </div>

      {open && (
        <div className="ws-stack">
          <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-border/70 bg-background/60 p-3">
            <div className="flex flex-wrap items-center gap-2">
              <select
                aria-label="从工作台岗位导入到 Offer 对比"
                value={selectedImportId}
                onChange={e => setSelectedImportId(e.target.value)}
                className="h-9 rounded-lg border border-border bg-card px-2.5 text-xs"
              >
                <option value="">从工作台岗位导入预填…</option>
                {jobs.map(j => (
                  <option key={j.id} value={j.id}>
                    {j.company} · {j.title}{j.salary ? ` (${j.salary})` : ''}
                  </option>
                ))}
              </select>
              <Button type="button" size="sm" variant="outline" disabled={!selectedImportId || offers.length >= 4} onClick={importJob}>
                导入对比
              </Button>
            </div>
            <Button type="button" size="sm" variant="outline" disabled={offers.length >= 4} onClick={addBlank}>
              <Plus size={14} aria-hidden="true" />新增 Offer ({offers.length}/4)
            </Button>
          </div>

          <div className="grid gap-3 md:grid-cols-2">
            {evaluated.map(({ item, metrics }) => {
              const riskMeta = RISK_OPTIONS.find(r => r.value === item.riskLevel) ?? RISK_OPTIONS[3]
              const isBestTotal = item.id === bestTotalId
              const isBestHourly = item.id === bestHourlyId
              return (
                <article
                  key={item.id}
                  className={`rounded-2xl border p-4 transition-colors ${
                    isBestHourly
                      ? 'border-primary/45 bg-primary/[0.04]'
                      : 'border-border/80 bg-card/75'
                  }`}
                >
                  <div className="mb-3 flex items-start justify-between gap-2">
                    <div className="min-w-0 flex-1 space-y-1.5">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <input
                          aria-label="公司名称"
                          value={item.company}
                          onChange={e => updateOffer(item.id, 'company', e.target.value)}
                          placeholder="公司名称"
                          className="h-8 min-w-[8rem] flex-1 rounded-md border border-border bg-background px-2 text-xs font-semibold"
                        />
                        <input
                          aria-label="岗位名称"
                          value={item.role}
                          onChange={e => updateOffer(item.id, 'role', e.target.value)}
                          placeholder="岗位名称"
                          className="h-8 min-w-[7rem] flex-1 rounded-md border border-border bg-background px-2 text-xs"
                        />
                      </div>
                      <div className="flex flex-wrap items-center gap-1.5">
                        {isBestTotal && (
                          <span className="ws-pill ws-pill-green"><Award size={12} aria-hidden="true" />综合总包最高</span>
                        )}
                        {isBestHourly && (
                          <span className="ws-pill ws-pill-green"><Clock size={12} aria-hidden="true" />等效时薪最高</span>
                        )}
                        <span className={riskMeta.badge}>企业风险：{riskMeta.label}</span>
                      </div>
                    </div>
                    {offers.length > 1 && (
                      <button
                        type="button"
                        onClick={() => removeOffer(item.id)}
                        aria-label={`移除 ${item.company}`}
                        className="rounded-md p-1.5 text-muted-foreground hover:bg-muted hover:text-foreground"
                      >
                        <Trash2 size={14} />
                      </button>
                    )}
                  </div>

                  {/* 关键数值 KPI */}
                  <div className="mb-3 grid grid-cols-3 gap-2 rounded-xl border border-border/60 bg-background/70 p-2.5 text-center">
                    <div>
                      <div className="text-[10px] text-muted-foreground">综合年包（含双边公积金）</div>
                      <div className="mt-0.5 text-sm font-bold text-primary tabular-nums">{metrics.annualComprehensiveW} 万</div>
                    </div>
                    <div>
                      <div className="text-[10px] text-muted-foreground">税前年现金 / 公积金</div>
                      <div className="mt-0.5 text-xs font-semibold tabular-nums">{metrics.annualCashW}万 / +{metrics.annualHousingFundW}万</div>
                    </div>
                    <div>
                      <div className="text-[10px] text-muted-foreground">等效时薪（含通勤）</div>
                      <div className="mt-0.5 text-sm font-bold text-emerald-700 dark:text-emerald-300 tabular-nums">¥{metrics.effectiveHourlyYuan}/h</div>
                    </div>
                  </div>

                  {/* 参数输入网格 */}
                  <div className="grid grid-cols-2 gap-2 text-xs sm:grid-cols-4">
                    <label className="space-y-0.5">
                      <span className="text-[11px] text-muted-foreground">月薪 (K)</span>
                      <input type="number" min={0} step={0.5} value={item.monthlyK}
                        onChange={e => updateOffer(item.id, 'monthlyK', Number(e.target.value) || 0)}
                        className="h-8 w-full rounded-md border border-border bg-background px-2 text-xs tabular-nums" />
                    </label>
                    <label className="space-y-0.5">
                      <span className="text-[11px] text-muted-foreground">发薪月数</span>
                      <input type="number" min={12} max={24} step={0.5} value={item.months}
                        onChange={e => updateOffer(item.id, 'months', Number(e.target.value) || 12)}
                        className="h-8 w-full rounded-md border border-border bg-background px-2 text-xs tabular-nums" />
                    </label>
                    <label className="space-y-0.5">
                      <span className="text-[11px] text-muted-foreground">额外奖金 (万/年)</span>
                      <input type="number" min={0} step={0.5} value={item.annualBonusW}
                        onChange={e => updateOffer(item.id, 'annualBonusW', Number(e.target.value) || 0)}
                        className="h-8 w-full rounded-md border border-border bg-background px-2 text-xs tabular-nums" />
                    </label>
                    <label className="space-y-0.5">
                      <span className="text-[11px] text-muted-foreground">股票期权 (万/年)</span>
                      <input type="number" min={0} step={0.5} value={item.equityAnnualW}
                        onChange={e => updateOffer(item.id, 'equityAnnualW', Number(e.target.value) || 0)}
                        className="h-8 w-full rounded-md border border-border bg-background px-2 text-xs tabular-nums" />
                    </label>
                    <label className="space-y-0.5">
                      <span className="text-[11px] text-muted-foreground">公积金单边 (%)</span>
                      <input type="number" min={0} max={24} step={1} value={item.housingFundPct}
                        onChange={e => updateOffer(item.id, 'housingFundPct', Number(e.target.value) || 0)}
                        className="h-8 w-full rounded-md border border-border bg-background px-2 text-xs tabular-nums" />
                    </label>
                    <label className="space-y-0.5">
                      <span className="text-[11px] text-muted-foreground">单程通勤 (分)</span>
                      <input type="number" min={0} max={240} step={5} value={item.commuteMinutesOneWay}
                        onChange={e => updateOffer(item.id, 'commuteMinutesOneWay', Number(e.target.value) || 0)}
                        className="h-8 w-full rounded-md border border-border bg-background px-2 text-xs tabular-nums" />
                    </label>
                    <label className="space-y-0.5">
                      <span className="text-[11px] text-muted-foreground">日均工时 (h)</span>
                      <input type="number" min={4} max={16} step={0.5} value={item.workHoursPerDay}
                        onChange={e => updateOffer(item.id, 'workHoursPerDay', Number(e.target.value) || 8)}
                        className="h-8 w-full rounded-md border border-border bg-background px-2 text-xs tabular-nums" />
                    </label>
                    <label className="space-y-0.5">
                      <span className="text-[11px] text-muted-foreground">企业风险评级</span>
                      <select
                        value={item.riskLevel}
                        onChange={e => updateOffer(item.id, 'riskLevel', e.target.value as OfferRiskLevel)}
                        className="h-8 w-full rounded-md border border-border bg-background px-1.5 text-xs"
                      >
                        {RISK_OPTIONS.map(r => <option key={r.value} value={r.value}>{r.label}</option>)}
                      </select>
                    </label>
                  </div>
                  <div className="mt-2 flex flex-wrap items-center justify-between gap-2 text-[11px] text-muted-foreground">
                    <span>日均总投入 {metrics.dailyTotalHours}h（工时 {item.workHoursPerDay}h + 往返通勤 {Math.round((item.commuteMinutesOneWay * 2) / 6) / 10}h）</span>
                    <span>折算月均现金 {metrics.monthlyAvgCashK}K</span>
                  </div>
                </article>
              )
            })}
          </div>
        </div>
      )}
    </section>
  )
}
