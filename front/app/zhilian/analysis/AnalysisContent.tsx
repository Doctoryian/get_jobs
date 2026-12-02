"use client"

import { useEffect, useMemo, useRef, useState } from "react"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import PageHeader from "@/app/components/PageHeader"
import { BiRefresh, BiDownload, BiBarChart, BiLineChart, BiBriefcase } from "react-icons/bi"
import { parseSalary } from "@/lib/salary"
import { exportCsvFile, safeHttpUrl } from "@/lib/utils"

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
    byCompany: NameValue[]
    byExperience: NameValue[]
    byDegree: NameValue[]
    salaryBuckets: BucketValue[]
    dailyTrend?: NameValue[]
  }
}

type ZhilianJob = {
  jobId: string
  companyName?: string
  jobTitle?: string
  salary?: string
  location?: string
  experience?: string
  degree?: string
  deliveryStatus?: string
  jobLink?: string
  createTime?: string
}

type PagedResult = {
  items: ZhilianJob[]
  total: number
  page: number
  size: number
}

import { API_BASE } from "@/lib/api"
import type { Chart as ChartInstance } from "chart.js"

const CATEGORY_COLORS = [
  "#3b82f6",
  "#10b981",
  "#f59e0b",
  "#ef4444",
  "#6366f1",
  "#22c55e",
  "#fb7185",
  "#a78bfa",
  "#f97316",
  "#06b6d4",
  "#4ade80",
  "#2dd4bf",
  "#f472b6",
  "#64748b",
]

function ChartCanvas({
  type,
  labels,
  data,
  title,
  color = "#3b82f6",
  colors,
}: {
  type: "pie" | "bar" | "line"
  labels: string[]
  data: number[]
  title?: string
  color?: string
  colors?: string[]
}) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null)
  const chartRef = useRef<ChartInstance<"pie" | "bar" | "line"> | null>(null)


  useEffect(() => {
    const ctx = canvasRef.current?.getContext("2d")
    if (!ctx) return

    if (chartRef.current) {
      chartRef.current.destroy()
      chartRef.current = null
    }

    let cancelled = false

    const pieColorsBase = [
      "#3b82f6",
      "#10b981",
      "#f59e0b",
      "#ef4444",
      "#6366f1",
      "#22c55e",
      "#fb7185",
      "#a78bfa",
      "#f97316",
      "#06b6d4",
    ]

    const backgroundColor = (() => {
      if (type === "pie") {
        const arr = (colors?.length ? colors : pieColorsBase).slice(0, labels.length)
        return arr
      }
      if (type === "bar" && colors?.length) {
        return colors.slice(0, data.length)
      }
      return color ?? "#3b82f6"
    })()

    const borderColor = (() => {
      if (type === "pie") return undefined
      if (type === "bar" && colors?.length) return colors.slice(0, data.length)
      return color
    })()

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

    ;(async () => {
      try {
        const Chart = (await import("chart.js/auto")).default
        if (cancelled) return
        chartRef.current = new Chart(ctx, {
          type,
          data: { labels, datasets: [dataset] },
          options: {
            responsive: true,
            maintainAspectRatio: false,
            plugins: {
              legend: { display: type === "pie" },
              title: { display: !!title, text: title },
            },
            scales: type !== "pie" ? { x: { ticks: { autoSkip: true } }, y: { beginAtZero: true } } : undefined,
          },
        })
      } catch (error) {
        console.error("Failed to create chart:", error)
      }
    })()

    return () => {
      cancelled = true
      if (chartRef.current) {
        chartRef.current.destroy()
        chartRef.current = null
      }
    }
  }, [type, labels, data, title, color, colors])

  return <canvas ref={canvasRef} className="w-full h-64" />
}

function formatDateOnly(s?: string) {
  if (!s) return ""
  try {
    const d = new Date(s)
    if (isNaN(d.getTime())) return s
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`
  } catch {
    return s
  }
}

function badgeClass(type: "status" | "delivery", text?: string) {
  const base = "px-2 py-0.5 rounded text-xs"
  if (type === "delivery") {
    if (!text || text === "未投递") return `${base} bg-yellow-100 text-yellow-800 dark:bg-yellow-900/40 dark:text-yellow-200`
    if (text === "已投递") return `${base} bg-green-100 text-green-800 dark:bg-green-900/40 dark:text-green-200`
    if (text === "已过滤") return `${base} bg-gray-100 text-gray-800 dark:bg-gray-900/40 dark:text-gray-200`
    if (text === "投递失败") return `${base} bg-red-100 text-red-800 dark:bg-red-900/40 dark:text-red-200`
    return `${base} bg-gray-100 text-gray-800`
  }
  return base
}

export default function AnalysisContent({ showHeader = false }: { showHeader?: boolean }) {
  const [stats, setStats] = useState<StatsResponse | null>(null)
  const [loadingStats, setLoadingStats] = useState(true)

  const [items, setItems] = useState<ZhilianJob[]>([])
  const [total, setTotal] = useState(0)
  const [page, setPage] = useState(1)
  const [size, setSize] = useState(20)
  const [inputPage, setInputPage] = useState<number | string>(1)
  const [inputSize, setInputSize] = useState<number | string>(20)

  const [statuses, setStatuses] = useState<string[]>([])
  const [location, setLocation] = useState<string>("")
  const [experience, setExperience] = useState<string>("")
  const [degree, setDegree] = useState<string>("")
  const [minK, setMinK] = useState<number | string>("")
  const [maxK, setMaxK] = useState<number | string>("")
  const [keyword, setKeyword] = useState<string>("")

  const [exporting, setExporting] = useState(false)
  const [loadingList, setLoadingList] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [computedSalaryBuckets, setComputedSalaryBuckets] = useState<BucketValue[]>([])

  const statusOptions = ["未投递", "已投递", "已过滤", "投递失败"]

  useEffect(() => { setInputPage(page) }, [page])
  useEffect(() => { setInputSize(size) }, [size])

  const buildFilterParams = () => {
    const params = new URLSearchParams()
    if (statuses.length) params.set("statuses", statuses.join(","))
    if (location) params.set("location", location)
    if (experience) params.set("experience", experience)
    if (degree) params.set("degree", degree)
    const minStr = String(minK).trim()
    const minNum = Number(minStr)
    if (minStr !== "" && Number.isFinite(minNum)) params.set("minK", String(minNum))
    const maxStr = String(maxK).trim()
    const maxNum = Number(maxStr)
    if (maxStr !== "" && Number.isFinite(maxNum)) params.set("maxK", String(maxNum))
    if (keyword) params.set("keyword", keyword)
    return params
  }

  const loadList = async (toPage = page, toSize = size) => {
    const safePage = Math.max(1, Math.floor(Number(toPage) || 1))
    const safeSize = Math.max(1, Math.min(1000, Math.floor(Number(toSize) || 20)))
    try {
      setLoadingList(true)
      setErrorMsg(null)
      const params = buildFilterParams()
      params.set("page", String(safePage))
      params.set("size", String(safeSize))
      const res = await fetch(`${API_BASE}/api/zhilian/list?${params.toString()}`)
      if (!res.ok) throw new Error(`列表加载失败（HTTP ${res.status}）`)
      const data: PagedResult = await res.json()
      setItems(Array.isArray(data?.items) ? data.items : [])
      setTotal(typeof data?.total === "number" ? data.total : 0)
      setPage(data?.page || safePage)
      setSize(data?.size || safeSize)
    } catch (e) {
      console.error("fetch zhilian list failed", e)
      setErrorMsg(e instanceof Error ? e.message : "加载岗位列表失败，请确认本机服务已启动")
    } finally {
      setLoadingList(false)
    }
  }

  const loadStats = async () => {
    try {
      setLoadingStats(true)
      setErrorMsg(null)
      const params = buildFilterParams()
      const res = await fetch(`${API_BASE}/api/zhilian/stats?${params.toString()}`)
      if (!res.ok) throw new Error(`统计加载失败（HTTP ${res.status}）`)
      const data: StatsResponse = await res.json()
      if (!data?.charts || !data?.kpi) throw new Error("统计接口返回数据格式异常")
      setStats(data)
      const apiBuckets = data.charts.salaryBuckets || []
      const sum = apiBuckets.reduce((a, b) => a + (b?.value || 0), 0)
      if (apiBuckets.length === 0 || sum === 0) {
        void refreshComputedSalaryBuckets(params)
      } else {
        setComputedSalaryBuckets([])
      }
    } catch (e) {
      console.error("fetch zhilian stats failed", e)
      setErrorMsg(e instanceof Error ? e.message : "加载统计数据失败，请确认本机服务已启动")
    } finally {
      setLoadingStats(false)
    }
  }

  useEffect(() => {
    void loadList(1, size)
    void loadStats()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const exportCSV = async () => {
    try {
      setExporting(true)
      setErrorMsg(null)
      const baseParams = buildFilterParams()

      const pageSize = 1000
      let currentPage = 1
      let all: ZhilianJob[] = []
      let totalCount = 0

      while (true) {
        const params = new URLSearchParams(baseParams)
        params.set("page", String(currentPage))
        params.set("size", String(pageSize))
        const res = await fetch(`${API_BASE}/api/zhilian/list?${params.toString()}`)
        if (!res.ok) throw new Error(`导出失败（HTTP ${res.status}）`)
        const data: PagedResult = await res.json()
        const chunk = data.items || []
        if (currentPage === 1) totalCount = data.total || chunk.length
        all = all.concat(chunk)
        if (all.length >= totalCount || chunk.length === 0) break
        currentPage += 1
      }

      const header = [
        "公司名称",
        "岗位名称",
        "薪资",
        "工作地点",
        "经验",
        "学历",
        "投递状态",
        "链接",
        "创建时间",
      ]
      const rows = all.map((it) => [
        it.companyName || "",
        it.jobTitle || "",
        it.salary || "",
        it.location || "",
        it.experience || "",
        it.degree || "",
        it.deliveryStatus || "",
        it.jobLink || "",
        formatDateOnly(it.createTime),
      ])

      exportCsvFile(`zhilian_jobs_${new Date().toISOString().slice(0, 10)}.csv`, header, rows)
    } catch (e) {
      console.error("export csv failed", e)
      setErrorMsg(e instanceof Error ? e.message : "导出失败，请稍后重试")
    } finally {
      setExporting(false)
    }
  }

  const refreshComputedSalaryBuckets = async (baseParams: URLSearchParams) => {
    try {
      const pageSize = 1000
      let currentPage = 1
      let totalCount = 0
      const ks: number[] = []

      while (true) {
        const params = new URLSearchParams(baseParams)
        params.set("page", String(currentPage))
        params.set("size", String(pageSize))
        const res = await fetch(`${API_BASE}/api/zhilian/list?${params.toString()}`)
        if (!res.ok) break
        const data: PagedResult = await res.json()
        const chunk = data.items || []
        if (currentPage === 1) totalCount = data.total || chunk.length
        for (const it of chunk) {
          const info = parseSalary(it.salary)
          if (info && !isNaN(info.medianK)) ks.push(info.medianK)
        }
        if (currentPage * pageSize >= totalCount || chunk.length === 0) break
        currentPage += 1
      }

      if (!ks.length) { setComputedSalaryBuckets([]); return }

      const buckets: { key: string; min: number; max: number | null }[] = [
        { key: "0-10K", min: 0, max: 10 },
        { key: "10-15K", min: 10, max: 15 },
        { key: "15-20K", min: 15, max: 20 },
        { key: "20-25K", min: 20, max: 25 },
        { key: ">=25K", min: 25, max: null },
      ]
      const counts = buckets.map((b) => ks.filter((k) => (b.max == null ? k >= b.min : k >= b.min && k < b.max)).length)
      setComputedSalaryBuckets(buckets.map((b, i) => ({ bucket: b.key, value: counts[i] })))
    } catch (e) {
      console.error("compute salary buckets failed", e)
      setComputedSalaryBuckets([])
    }
  }

  const kpiCards = useMemo(() => {
    const k = stats?.kpi
    const avgMonthlyKFromItems = (() => {
      if (!items?.length) return undefined
      const ks: number[] = []
      for (const it of items) {
        const info = parseSalary(it.salary)
        if (info && !isNaN(info.medianK)) ks.push(info.medianK)
      }
      if (!ks.length) return undefined
      const sum = ks.reduce((a, b) => a + b, 0)
      return Math.round((sum / ks.length) * 10) / 10
    })()
    return [
      { title: "总岗位数", value: k?.total ?? 0 },
      { title: "已投递", value: k?.delivered ?? 0 },
      { title: "未投递", value: k?.pending ?? 0 },
      { title: "平均月薪(K)", value: (k?.avgMonthlyK ?? avgMonthlyKFromItems ?? 0) },
    ]
  }, [stats, items])

  const totalPages = Math.max(1, Math.ceil(total / Math.max(1, size)))

  return (
    <div className="space-y-8">
      {showHeader && (
        <PageHeader title="智联 投递分析" subtitle="基于 zhilian_data 表的统计图与列表分析" icon={<BiBarChart size={28} />} />
      )}

      {errorMsg && (
        <div role="alert" className="rounded-lg border border-destructive/30 bg-destructive/10 px-4 py-3 text-sm text-destructive">
          {errorMsg}
        </div>
      )}

      {/* KPI 卡片 */}
      <div className="grid grid-cols-2 md:grid-cols-4 gap-4">
        {kpiCards.map((c, idx) => (
          <Card key={idx} className="border">
            <CardHeader>
              <CardTitle className="text-sm">{c.title}</CardTitle>
              <CardDescription className="text-xl font-semibold">{c.value}</CardDescription>
            </CardHeader>
          </Card>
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
              {statusOptions.map((s) => (
                <button
                  key={s}
                  type="button"
                  onClick={() => setStatuses((prev) => (prev.includes(s) ? prev.filter((x) => x !== s) : [...prev, s]))}
                  className={`cursor-pointer rounded-md border px-2.5 py-1 text-xs font-medium transition-colors ${statuses.includes(s) ? "border-primary bg-primary text-primary-foreground" : "border-transparent bg-card text-muted-foreground hover:border-border hover:text-foreground"}`}
                >
                  {s}
                </button>
              ))}
              <button type="button" className="cursor-pointer rounded-md border border-border bg-card px-2.5 py-1 text-xs font-medium text-muted-foreground hover:text-foreground" onClick={() => setStatuses([])}>重置</button>
            </div>
          </div>
        </CardHeader>
        <CardContent>
          <div className="grid grid-cols-1 md:grid-cols-6 gap-4">
            <div className="space-y-2">
              <Label>地区</Label>
              <Input placeholder="如：北京" value={location} onChange={(e) => setLocation(e.target.value)} />
            </div>
            <div className="space-y-2">
              <Label>经验</Label>
              <Input placeholder="如：3-5年" value={experience} onChange={(e) => setExperience(e.target.value)} />
            </div>
            <div className="space-y-2">
              <Label>学历</Label>
              <Input placeholder="如：本科" value={degree} onChange={(e) => setDegree(e.target.value)} />
            </div>
            <div className="space-y-2">
              <Label>最低K</Label>
              <Input type="number" placeholder="如：10" value={minK} onChange={(e) => setMinK(e.target.value)} />
            </div>
            <div className="space-y-2">
              <Label>最高K</Label>
              <Input type="number" placeholder="如：30" value={maxK} onChange={(e) => setMaxK(e.target.value)} />
            </div>
            <div className="space-y-2">
              <Label>关键词</Label>
              <Input placeholder="公司或岗位关键词" value={keyword} onChange={(e) => setKeyword(e.target.value)} />
            </div>
          </div>

          <div className="mt-4 flex items-center gap-3">
            <Button variant="default" onClick={() => { void loadList(1, size); void loadStats() }} disabled={loadingStats || loadingList}>
              <BiRefresh className="mr-1" /> {loadingStats || loadingList ? "加载中..." : "应用筛选"}
            </Button>
            <Button variant="outline" onClick={() => void loadList(1, size)} disabled={loadingList}>
              <BiBriefcase className="mr-1" /> 刷新列表
            </Button>
            <Button variant="outline" onClick={exportCSV} disabled={exporting}>
              <BiDownload className="mr-1" /> {exporting ? "导出中..." : "导出CSV"}
            </Button>
          </div>
        </CardContent>
      </Card>

      {/* 图表区 */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
        <Card>
          <CardHeader>
            <CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 投递状态分布</CardTitle>
            <CardDescription>按 delivery_status 聚合</CardDescription>
          </CardHeader>
          <CardContent>
            {stats ? (
              <ChartCanvas type="pie" labels={stats.charts.byStatus.map((x) => x.name)} data={stats.charts.byStatus.map((x) => x.value)} colors={CATEGORY_COLORS} />
            ) : (
              <div className="text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 城市TOP10</CardTitle>
            <CardDescription>按地区聚合</CardDescription>
          </CardHeader>
          <CardContent>
            {stats ? (
              <ChartCanvas type="bar" labels={stats.charts.byCity.map((x) => x.name)} data={stats.charts.byCity.map((x) => x.value)} color="#3b82f6" />
            ) : (
              <div className="text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 公司岗位数TOP10</CardTitle>
            <CardDescription>按公司名称聚合</CardDescription>
          </CardHeader>
          <CardContent>
            {stats ? (
              <ChartCanvas type="bar" labels={stats.charts.byCompany.map((x) => x.name)} data={stats.charts.byCompany.map((x) => x.value)} color="#10b981" />
            ) : (
              <div className="text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 经验分布</CardTitle>
            <CardDescription>不同经验要求的岗位数</CardDescription>
          </CardHeader>
          <CardContent>
            {stats ? (
              <ChartCanvas type="bar" labels={stats.charts.byExperience.map((x) => x.name)} data={stats.charts.byExperience.map((x) => x.value)} color="#f59e0b" />
            ) : (
              <div className="text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle className="text-base flex items-center gap-2"><BiBarChart /> 学历分布</CardTitle>
            <CardDescription>不同学历要求的岗位数</CardDescription>
          </CardHeader>
          <CardContent>
            {stats ? (
              <ChartCanvas type="bar" labels={stats.charts.byDegree.map((x) => x.name)} data={stats.charts.byDegree.map((x) => x.value)} color="#6366f1" />
            ) : (
              <div className="text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle className="text-base flex items-center gap-2"><BiLineChart /> 薪资区间分布</CardTitle>
            <CardDescription>基于中位数K的桶聚合（后端或前端计算）</CardDescription>
          </CardHeader>
          <CardContent>
            {stats ? (
              <ChartCanvas type="line" labels={(computedSalaryBuckets.length ? computedSalaryBuckets : stats.charts.salaryBuckets).map((x) => x.bucket)} data={(computedSalaryBuckets.length ? computedSalaryBuckets : stats.charts.salaryBuckets).map((x) => x.value)} color="#ef4444" />
            ) : (
              <div className="text-muted-foreground">{loadingStats ? "加载中..." : "暂无统计数据"}</div>
            )}
          </CardContent>
        </Card>
      </div>

      {/* 列表区 */}
      <Card>
        <CardHeader>
          <CardTitle className="text-base">岗位列表</CardTitle>
          <CardDescription>分页展示符合筛选条件的岗位</CardDescription>
        </CardHeader>
        <CardContent>
          <div className="overflow-x-auto">
            <table className="min-w-full text-sm">
              <thead>
                <tr className="bg-muted">
                  <th className="py-2 px-3 text-left">公司</th>
                  <th className="py-2 px-3 text-left">岗位</th>
                  <th className="py-2 px-3 text-left">薪资</th>
                  <th className="py-2 px-3 text-left">地点</th>
                  <th className="py-2 px-3 text-left">经验</th>
                  <th className="py-2 px-3 text-left">学历</th>
                  <th className="py-2 px-3 text-left">投递状态</th>
                  <th className="py-2 px-3 text-left">链接</th>
                  <th className="py-2 px-3 text-left">创建时间</th>
                </tr>
              </thead>
              <tbody>
                {items.map((it, idx) => {
                  const safeHref = safeHttpUrl(it.jobLink)
                  return (
                  <tr key={`${it.jobId}-${idx}`} className="border-t">
                    <td className="py-2 px-3 whitespace-nowrap">{it.companyName || ""}</td>
                    <td className="py-2 px-3 whitespace-nowrap">{it.jobTitle || ""}</td>
                    <td className="py-2 px-3 whitespace-nowrap">{it.salary || ""}</td>
                    <td className="py-2 px-3 whitespace-nowrap">{it.location || ""}</td>
                    <td className="py-2 px-3 whitespace-nowrap">{it.experience || ""}</td>
                    <td className="py-2 px-3 whitespace-nowrap">{it.degree || ""}</td>
                    <td className="py-2 px-3 whitespace-nowrap">
                      <span className={badgeClass("delivery", it.deliveryStatus)}>{it.deliveryStatus || ""}</span>
                    </td>
                    <td className="py-2 px-3 whitespace-nowrap">
                      {safeHref ? (
                        <a href={safeHref} target="_blank" rel="noopener noreferrer" className="text-primary hover:underline">打开</a>
                      ) : (
                        <span className="text-muted-foreground">-</span>
                      )}
                    </td>
                    <td className="py-2 px-3 whitespace-nowrap">{formatDateOnly(it.createTime)}</td>
                  </tr>
                  )
                })}
              </tbody>
            </table>
          </div>

          {/* 分页 */}
          <div className="mt-4 flex flex-wrap items-center gap-2">
            <Button variant="outline" onClick={() => void loadList(Math.max(1, page - 1), size)} disabled={loadingList || page <= 1}>
              上一页
            </Button>
            <div className="text-sm">第 {page} 页 / 共 {totalPages} 页</div>
            <Button variant="outline" onClick={() => void loadList(page + 1, size)} disabled={loadingList || page >= totalPages}>
              下一页
            </Button>
            <Label className="text-sm ml-2">页码</Label>
            <Input
              type="number"
              className="w-20"
              value={inputPage}
              onChange={(e) => setInputPage(e.target.value)}
            />
            <Label className="text-sm">每页条数</Label>
            <Input
              type="number"
              className="w-24"
              value={inputSize}
              onChange={(e) => setInputSize(e.target.value)}
            />
            <Button
              variant="outline"
              onClick={() => {
                const p = Math.max(1, Number(inputPage) || 1)
                const s = Math.max(1, Math.min(1000, Number(inputSize) || size))
                void loadList(p, s)
              }}
              disabled={loadingList}
            >
              跳转
            </Button>
            <div className="ml-auto text-sm text-muted-foreground">共 {total} 条</div>
          </div>
        </CardContent>
      </Card>
    </div>
  )
}
