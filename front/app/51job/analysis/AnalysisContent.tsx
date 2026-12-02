"use client"

import { useEffect, useMemo, useRef, useState } from "react"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { Select } from "@/components/ui/select"
import PageHeader from "@/app/components/PageHeader"
import { BiRefresh, BiDownload, BiBarChart, BiLineChart, BiPieChart, BiBriefcase } from "react-icons/bi"

type NameValue = { name: string; value: number }
type BucketValue = { bucket: string; value: number }

type StatsResponse = {
  kpi: {
    total: number
    delivered: number
    pending: number
    filtered: number
    failed: number
    avgMonthlyK?: number | null
  }
  charts: {
    byStatus: NameValue[]
    byCity: NameValue[]
    byIndustry: NameValue[]
    byCompany: NameValue[]
    byExperience: NameValue[]
    byDegree: NameValue[]
    salaryBuckets: BucketValue[]
    dailyTrend: NameValue[]
  }
}

type Job51Item = {
  jobId: number
  companyName?: string
  jobName?: string
  salary?: string
  location?: string
  experience?: string
  degree?: string
  hrName?: string
  deliveryStatus?: string
  jobUrl?: string
  publishTime?: string
  createdAt?: string
  industry?: string
  companyScale?: string
}

type PagedResult51 = {
  items: Job51Item[]
  total: number
  page: number
  size: number
}

import { API_BASE } from "@/lib/api"
import { exportCsvFile, safeHttpUrl } from "@/lib/utils"
import type { Chart as ChartInstance } from "chart.js"
const CATEGORY_COLORS = [
  "#3b82f6","#10b981","#f59e0b","#ef4444","#6366f1","#22c55e","#fb7185","#a78bfa","#f97316","#06b6d4"
]

function ChartCanvas({ type, labels, data, title, color = "#3b82f6", colors }:{ type:"pie"|"bar"|"line"; labels:string[]; data:number[]; title?:string; color?:string; colors?:string[] }) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null)
  const chartRef = useRef<ChartInstance<"pie" | "bar" | "line"> | null>(null)
  useEffect(()=>{
    const ctx = canvasRef.current?.getContext("2d"); if (!ctx) return
    if (chartRef.current){ chartRef.current.destroy(); chartRef.current=null }
    let cancelled=false
    const pieColorsBase=["#3b82f6","#10b981","#f59e0b","#ef4444","#6366f1","#22c55e","#fb7185","#a78bfa","#f97316","#06b6d4"]
    const backgroundColor = (()=>{ if (type==="pie"){ const arr=(colors?.length?colors:pieColorsBase).slice(0,labels.length); return arr } if (type==="bar"&&colors?.length){ return colors.slice(0,data.length) } return color ?? "#3b82f6" })()
    const borderColor = (()=>{ if (type==="pie") return undefined; if (type==="bar"&&colors?.length) return colors.slice(0,data.length); return color })()
    const dataset = {
      label: title || "",
      data,
      backgroundColor,
      borderColor,
      ...(type === "line" ? {
        fill: false,
        pointBackgroundColor: color,
        pointBorderColor: color,
      } : {}),
    }
    ;(async()=>{ try{ const Chart = (await import("chart.js/auto")).default; if (cancelled) return; chartRef.current = new Chart(ctx,{ type, data:{ labels, datasets:[dataset] }, options:{ responsive:true, maintainAspectRatio:false, plugins:{ legend:{ display: type==="pie" }, title:{ display:!!title, text:title } }, scales: type!=="pie" ? { x:{ ticks:{ autoSkip:true } }, y:{ beginAtZero:true } } : undefined } }) }catch(e){ console.error("Failed to create chart:",e) } })()
    return ()=>{ cancelled=true; if (chartRef.current){ chartRef.current.destroy(); chartRef.current=null } }
  },[type,labels,data,title,color,colors])
  return <canvas ref={canvasRef} className="w-full h-64" />
}

export default function AnalysisContent({ showHeader = false }:{ showHeader?: boolean }) {
  const [stats,setStats]=useState<StatsResponse|null>(null)
  const [loadingStats,setLoadingStats]=useState(true)
  const [items,setItems]=useState<Job51Item[]>([])
  const [total,setTotal]=useState(0)
  const [page,setPage]=useState(1)
  const [size,setSize]=useState(20)
  const [inputPage,setInputPage]=useState<number|string>(1)
  const [inputSize,setInputSize]=useState<number|string>(20)

  const [statuses,setStatuses]=useState<string[]>([])
  const [location,setLocation]=useState<string>("")
  const [experience,setExperience]=useState<string>("")
  const [degree,setDegree]=useState<string>("")
  const [minK,setMinK]=useState<string>("")
  const [maxK,setMaxK]=useState<string>("")
  const [keyword,setKeyword]=useState<string>("")
  const [loadingList,setLoadingList]=useState(false)
  const [reloading,setReloading]=useState(false)
  const [exporting,setExporting]=useState(false)
  const [errorMsg,setErrorMsg]=useState<string | null>(null)

  const statusOptions = ["未投递","已投递"]

  useEffect(()=>{ setInputPage(page) },[page])
  useEffect(()=>{ setInputSize(size) },[size])

  const formatDateOnly = (s?:string)=>{ if (!s) return ""; const d = new Date(s); if (!isNaN(d.getTime())){ const y=d.getFullYear(); const m=String(d.getMonth()+1).padStart(2,"0"); const day=String(d.getDate()).padStart(2,"0"); return `${y}-${m}-${day}` } return s.slice(0,10) }

  const buildFilterParams = () => {
    const params = new URLSearchParams()
    if (statuses.length) params.set("statuses", statuses.join(","))
    if (location) params.set("location", location)
    if (experience) params.set("experience", experience)
    if (degree) params.set("degree", degree)
    const minNum = Number(minK)
    if (minK.trim() !== "" && Number.isFinite(minNum)) params.set("minK", String(minNum))
    const maxNum = Number(maxK)
    if (maxK.trim() !== "" && Number.isFinite(maxNum)) params.set("maxK", String(maxNum))
    if (keyword) params.set("keyword", keyword)
    return params
  }

  const loadList = async (toPage=page, toSize=size)=>{
    const params = buildFilterParams()
    params.set("page", String(toPage))
    params.set("size", String(toSize))
    try{
      setLoadingList(true)
      setErrorMsg(null)
      const res = await fetch(`${API_BASE}/api/51job/list?${params.toString()}`)
      if (!res.ok) throw new Error(`列表加载失败（HTTP ${res.status}）`)
      const data:PagedResult51 = await res.json()
      setItems(Array.isArray(data?.items) ? data.items : [])
      setTotal(typeof data?.total === "number" ? data.total : 0)
      setPage(data?.page || toPage)
      setSize(data?.size || toSize)
    }catch(e){
      console.error("fetch list failed",e)
      setErrorMsg(e instanceof Error ? e.message : "加载岗位列表失败，请确认本机服务已启动")
    } finally { setLoadingList(false) }
  }

  const loadStats = async ()=>{
    const params = buildFilterParams()
    try{
      setLoadingStats(true)
      setErrorMsg(null)
      const res = await fetch(`${API_BASE}/api/51job/stats?${params.toString()}`)
      if (!res.ok) throw new Error(`统计加载失败（HTTP ${res.status}）`)
      const data:StatsResponse = await res.json()
      if (!data?.charts || !data?.kpi) throw new Error("统计接口返回数据格式异常")
      setStats(data)
    }catch(e){
      console.error("fetch stats failed",e)
      setErrorMsg(e instanceof Error ? e.message : "加载统计数据失败，请确认本机服务已启动")
    } finally { setLoadingStats(false) }
  }

  useEffect(()=>{
    void loadStats()
    void loadList(1, size)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  },[])

  const onReload = async ()=>{
    try{
      setReloading(true)
      setErrorMsg(null)
      const res=await fetch(`${API_BASE}/api/51job/reload`)
      if (!res.ok) throw new Error(`刷新失败（HTTP ${res.status}）`)
      await res.json()
      await loadList(1,size)
      await loadStats()
    }catch(e){
      console.error("reload failed",e)
      setErrorMsg(e instanceof Error ? e.message : "刷新数据失败")
    } finally { setReloading(false) }
  }

  const exportCSV = async ()=>{
    try{
      setExporting(true)
      setErrorMsg(null)
      const baseParams = buildFilterParams()

      const pageSize=1000; let currentPage=1; let all:Job51Item[]=[]; let totalCount=0
      while(true){
        const params=new URLSearchParams(baseParams)
        params.set("page", String(currentPage))
        params.set("size", String(pageSize))
        const res=await fetch(`${API_BASE}/api/51job/list?${params.toString()}`)
        if (!res.ok) throw new Error(`导出失败（HTTP ${res.status}）`)
        const data:PagedResult51=await res.json()
        const chunk=data.items||[]
        if (currentPage===1) totalCount=data.total||chunk.length
        all=all.concat(chunk)
        if (all.length>=totalCount || chunk.length===0) break
        currentPage+=1
      }

      const header=["公司名称","岗位名称","薪资","地点","经验","学历","HR","投递状态","链接","行业","公司规模","发布时间","创建时间"]
      const rows = all.map(it=>[
        it.companyName||"", it.jobName||"", it.salary||"", it.location||"", it.experience||"", it.degree||"", it.hrName||"", it.deliveryStatus||"", it.jobUrl||"", it.industry||"", it.companyScale||"", it.publishTime||"", it.createdAt||""
      ])
      exportCsvFile(`job51_jobs_${new Date().toISOString().slice(0,10)}.csv`, header, rows)
    }catch(e){
      console.error("export CSV failed",e)
      setErrorMsg(e instanceof Error ? e.message : "导出失败，请稍后重试")
    } finally { setExporting(false) }
  }

  const kpiCards = useMemo(()=>{ const k=stats?.kpi; return [ { title:"总岗位数", value:k?.total??0 }, { title:"已投递", value:k?.delivered??0 }, { title:"未投递", value:k?.pending??0 }, { title:"平均月薪(K)", value:k?.avgMonthlyK??0 } ] },[stats])

  return (
    <div className="space-y-8">
      {showHeader && (
        <PageHeader title="51job 投递分析" subtitle="基于 job51_data 表的统计图与列表分析" icon={<BiBarChart size={28} />} />
      )}

      {errorMsg && (
        <div role="alert" className="rounded-lg border border-destructive/30 bg-destructive/10 px-4 py-3 text-sm text-destructive">
          {errorMsg}
        </div>
      )}

      {/* KPI 卡片 */}
      <div className="grid grid-cols-2 md:grid-cols-4 gap-4">
        {kpiCards.map((c,idx)=> (
          <Card key={idx} className="border"><CardHeader><CardTitle className="text-sm">{c.title}</CardTitle><CardDescription className="text-xl font-semibold">{c.value}</CardDescription></CardHeader></Card>
        ))}
      </div>

      {/* 操作栏 */}
      <Card>
        <CardHeader className="space-y-0">
          <div className="flex flex-wrap items-center justify-between gap-4">
            <div>
              <CardTitle className="text-base">筛选与操作</CardTitle>
              <CardDescription>按状态、地区、经验、学历与薪资区间过滤列表</CardDescription>
            </div>
            <div className="flex flex-wrap gap-2 rounded-lg border border-border bg-muted/50 p-1.5">
              {statusOptions.map(s=> {
                const checked = statuses.includes(s)
                return (
                <label key={s} className={`inline-flex cursor-pointer items-center gap-2 rounded-md border px-2.5 py-1 text-xs font-medium transition-colors ${checked?"border-primary/40 bg-accent text-accent-foreground":"border-transparent bg-card text-muted-foreground hover:border-border hover:text-foreground"}`}>
                  <input type="checkbox" checked={checked} onChange={(e)=>{ setStatuses(prev=> e.target.checked ? Array.from(new Set([...prev,s])) : prev.filter(x=>x!==s) ) }} className="sr-only" />
                  <span className={`inline-flex h-3.5 w-3.5 items-center justify-center rounded border transition-colors ${checked?"border-primary bg-primary text-primary-foreground":"border-input bg-card"}`}>
                    {checked && (
                      <svg aria-hidden="true" viewBox="0 0 12 12" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" className="h-2.5 w-2.5">
                        <path d="M2.5 6.3 5 8.8 9.6 3.4" />
                      </svg>
                    )}
                  </span>
                  {s}
                </label>
                )
              })}
            </div>
          </div>
        </CardHeader>
        <CardContent>
          <div className="grid grid-cols-1 md:grid-cols-6 gap-4">
            <div><Label>城市</Label><Input value={location} onChange={e=>setLocation(e.target.value)} placeholder="如：深圳" /></div>
            <div><Label>经验</Label><Input value={experience} onChange={e=>setExperience(e.target.value)} placeholder="如：3-5年" /></div>
            <div><Label>学历</Label><Input value={degree} onChange={e=>setDegree(e.target.value)} placeholder="如：本科" /></div>
            <div><Label>最低月薪(K)</Label><Input type="number" value={minK} onChange={e=>setMinK(e.target.value)} placeholder="10" /></div>
            <div><Label>最高月薪(K)</Label><Input type="number" value={maxK} onChange={e=>setMaxK(e.target.value)} placeholder="30" /></div>
            <div><Label>关键词</Label><Input value={keyword} onChange={e=>setKeyword(e.target.value)} placeholder="公司/岗位/HR" /></div>
          </div>
          <div className="mt-4 flex gap-3">
            <Button onClick={async()=>{ await loadList(1,size); await loadStats() }} disabled={loadingList || loadingStats}><BiBarChart className="mr-2" /> {loadingList || loadingStats ? "加载中..." : "应用筛选"}</Button>
            <Button variant="success" onClick={exportCSV} disabled={exporting}><BiDownload className="mr-2" /> {exporting?"导出中...":"导出CSV"}</Button>
            <Button variant="outline" onClick={onReload} disabled={reloading}><BiRefresh className="mr-2" /> 刷新数据</Button>
          </div>
        </CardContent>
      </Card>

      {/* 图表区 */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-6">
        <Card><CardHeader><CardTitle className="text-base flex items-center gap-2"><BiPieChart /> 投递状态分布</CardTitle><CardDescription>已投递/未投递占比</CardDescription></CardHeader><CardContent>{stats?(<ChartCanvas type="pie" labels={stats.charts.byStatus.map(x=>x.name)} data={stats.charts.byStatus.map(x=>x.value)} />):(<div className="h-64 flex items-center justify-center border-2 border-dashed rounded-lg text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>)}</CardContent></Card>
        <Card><CardHeader><CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 行业TOP10</CardTitle><CardDescription>岗位按行业聚合</CardDescription></CardHeader><CardContent>{stats?(<ChartCanvas type="bar" labels={stats.charts.byIndustry.map(x=>x.name)} data={stats.charts.byIndustry.map(x=>x.value)} colors={CATEGORY_COLORS} />):(<div className="h-64 flex items-center justify-center border-2 border-dashed rounded-lg text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>)}</CardContent></Card>
        <Card><CardHeader><CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 公司岗位数TOP10</CardTitle><CardDescription>按公司名称聚合</CardDescription></CardHeader><CardContent>{stats?(<ChartCanvas type="bar" labels={stats.charts.byCompany.map(x=>x.name)} data={stats.charts.byCompany.map(x=>x.value)} colors={CATEGORY_COLORS} />):(<div className="h-64 flex items-center justify-center border-2 border-dashed rounded-lg text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>)}</CardContent></Card>
        <Card><CardHeader><CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 经验分布</CardTitle><CardDescription>不同经验要求的岗位数</CardDescription></CardHeader><CardContent>{stats?(<ChartCanvas type="bar" labels={stats.charts.byExperience.map(x=>x.name)} data={stats.charts.byExperience.map(x=>x.value)} colors={CATEGORY_COLORS} />):(<div className="h-64 flex items-center justify-center border-2 border-dashed rounded-lg text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>)}</CardContent></Card>
        <Card><CardHeader><CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 学历分布</CardTitle><CardDescription>不同学历要求的岗位数</CardDescription></CardHeader><CardContent>{stats?(<ChartCanvas type="bar" labels={stats.charts.byDegree.map(x=>x.name)} data={stats.charts.byDegree.map(x=>x.value)} colors={CATEGORY_COLORS} />):(<div className="h-64 flex items-center justify-center border-2 border-dashed rounded-lg text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>)}</CardContent></Card>
        <Card><CardHeader><CardTitle className="text-base flex items-center gap-2"><BiLineChart /> 薪资区间分布</CardTitle><CardDescription>基于中位数K的桶聚合</CardDescription></CardHeader><CardContent>{stats?(<ChartCanvas type="line" labels={stats.charts.salaryBuckets.map(x=>x.bucket)} data={stats.charts.salaryBuckets.map(x=>x.value)} color="#ef4444" />):(<div className="h-64 flex items-center justify-center border-2 border-dashed rounded-lg text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>)}</CardContent></Card>
      </div>

      {/* 列表 */}
      <Card>
        <CardHeader>
          <CardTitle className="text-base flex items-center gap-2"><BiBriefcase /> 岗位数据</CardTitle>
          <CardDescription>支持筛选、导出与刷新</CardDescription>
        </CardHeader>
        <CardContent>
          <div className="overflow-x-auto rounded-xl border border-stroke/30 dark:border-strokedark/30 shadow-lg">
            <table className="w-full table-fixed min-w-[1000px] bg-white dark:bg-blacksection">
              <thead>
                <tr className="bg-gradient-to-r from-blue-50 to-indigo-50 dark:from-blue-950/30 dark:to-indigo-950/30 border-b-2 border-blue-200 dark:border-blue-800">
                  <th className="w-40 px-4 py-3.5 text-left text-sm font-semibold">公司名称</th>
                  <th className="w-48 px-4 py-3.5 text-left text-sm font-semibold">岗位名称</th>
                  <th className="w-24 px-4 py-3.5 text-left text-sm font-semibold">薪资</th>
                  <th className="w-24 px-4 py-3.5 text-left text-sm font-semibold">地点</th>
                  <th className="w-24 px-4 py-3.5 text-left text-sm font-semibold">经验</th>
                  <th className="w-20 px-4 py-3.5 text-left text-sm font-semibold">学历</th>
                  <th className="w-28 px-4 py-3.5 text-left text-sm font-semibold">HR</th>
                  <th className="w-24 px-4 py-3.5 text-left text-sm font-semibold">投递状态</th>
                  <th className="w-16 px-4 py-3.5 text-left text-sm font-semibold">链接</th>
                  <th className="w-28 px-4 py-3.5 text-left text-sm font-semibold">行业</th>
                  <th className="w-28 px-4 py-3.5 text-left text-sm font-semibold">公司规模</th>
                  <th className="w-28 px-4 py-3.5 text-left text-sm font-semibold">发布时间</th>
                  <th className="w-28 px-4 py-3.5 text-left text-sm font-semibold">创建时间</th>
                </tr>
              </thead>
              <tbody>
                {items.length===0 ? (
                  <tr><td colSpan={13} className="px-4 py-12 text-center text-muted-foreground bg-gray-50 dark:bg-gray-900/20"><div className="flex flex-col items-center gap-3"><BiBriefcase className="text-4xl text-gray-300 dark:text-gray-600" /><p className="text-sm">暂无数据</p></div></td></tr>
                ) : (
                  items.map((it,idx)=> {
                    const safeHref = safeHttpUrl(it.jobUrl)
                    return (
                    <tr key={it.jobId} className={`group transition-colors border-b border-gray-200 dark:border-gray-700 last:border-b-0 ${idx%2===0?'bg-white dark:bg-blacksection hover:bg-blue-50/50 dark:hover:bg-blue-950/20':'bg-gray-50/50 dark:bg-gray-900/20 hover:bg-blue-50/50 dark:hover:bg-blue-950/20'}`}>
                      <td className="px-4 py-3 text-sm leading-6 align-top"><div className="truncate" title={it.companyName||'-'}>{it.companyName||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 align-top"><div className="truncate" title={it.jobName||'-'}>{it.jobName||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 whitespace-nowrap align-top"><div className="truncate" title={it.salary||'-'}>{it.salary||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 whitespace-nowrap align-top"><div className="truncate" title={it.location||'-'}>{it.location||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 whitespace-nowrap align-top"><div className="truncate" title={it.experience||'-'}>{it.experience||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 whitespace-nowrap align-top"><div className="truncate" title={it.degree||'-'}>{it.degree||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 align-top"><div className="truncate" title={it.hrName||'-'}>{it.hrName||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 whitespace-nowrap align-top"><span className={`px-2 py-1 rounded-full text-xs ${ (it.deliveryStatus||'').includes('已投递') ? 'bg-green-100 text-green-700 dark:bg-green-900/30 dark:text-green-300' : 'bg-slate-100 text-slate-700 dark:bg-slate-800/50 dark:text-slate-300' }`}>{it.deliveryStatus||'-'}</span></td>
                      <td className="px-4 py-3 text-sm leading-6 whitespace-nowrap align-top">{safeHref ? (<a href={safeHref} className="text-primary underline" target="_blank" rel="noopener noreferrer">链接</a>) : ('-')}</td>
                      <td className="px-4 py-3 text-sm leading-6 align-top"><div className="truncate" title={it.industry||'-'}>{it.industry||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 align-top"><div className="truncate" title={it.companyScale||'-'}>{it.companyScale||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 whitespace-nowrap align-top"><div className="truncate" title={it.publishTime||'-'}>{it.publishTime||'-'}</div></td>
                      <td className="px-4 py-3 text-sm leading-6 whitespace-nowrap align-top"><div className="truncate" title={formatDateOnly(it.createdAt)||'-'}>{formatDateOnly(it.createdAt)||'-'}</div></td>
                    </tr>
                    )
                  })
                )}
              </tbody>
            </table>
          </div>

          <div className="mt-4 flex items-center gap-3">
            <Button variant="outline" onClick={()=>loadList(Math.max(1,page-1), size)} disabled={loadingList || page<=1}>上一页</Button>
            <div className="text-sm">第 {page} 页 / 共 {Math.max(1, Math.ceil(total/size))} 页</div>
            <Button variant="outline" onClick={()=>loadList(page+1, size)} disabled={loadingList || page>=Math.ceil(total/size)}>下一页</Button>
            <div className="flex items-center gap-2 ml-4">
              <Label className="text-sm">页码</Label>
              <Input type="number" value={inputPage} onChange={e=>setInputPage(e.target.value)} onKeyDown={e=>{ if (e.key==='Enter'){ const toPage=Math.max(1, Number(inputPage)||1); loadList(toPage, size) } }} className="h-8 w-20" />
              <Label className="text-sm">每页</Label>
              <Select value={String(inputSize)} onChange={e=>{ const v=Number(e.target.value); setInputSize(v); loadList(1, Math.max(1,v)) }} className="h-9 w-24">
                <option value="20">20</option>
                <option value="50">50</option>
                <option value="100">100</option>
                <option value="200">200</option>
              </Select>
              <span className="text-sm text-muted-foreground">条</span>
            </div>
            <div className="ml-auto text-sm text-muted-foreground">共 {total} 条</div>
          </div>
        </CardContent>
      </Card>
    </div>
  )
}
