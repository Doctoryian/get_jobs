'use client'

import { useCallback, useEffect, useState } from 'react'
import { ArrowUpRight, Building2, ClipboardCheck, ExternalLink, Loader2, Save } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { API_BASE } from '@/lib/api'

type Registry = { apiUrl: string; apiHeader: string; apiKeyConfigured: boolean; configured: boolean; needsRepair?: boolean }
const endpoint = API_BASE + '/api/company/registry-config'

export default function CompanyRegistryConfigCard() {
  const [saved, setSaved] = useState<Registry>()
  const [busy, setBusy] = useState<'load' | 'save' | 'clear' | null>('load')
  const [form, setForm] = useState({ apiUrl: '', apiHeader: 'Authorization', apiKey: '' })
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)

  const accept = useCallback((data: Registry) => {
    if (typeof data?.apiUrl !== 'string' || typeof data.apiHeader !== 'string'
      || typeof data.apiKeyConfigured !== 'boolean' || typeof data.configured !== 'boolean') throw new Error()
    setSaved(data)
    setForm({ apiUrl: data.apiUrl, apiHeader: data.apiHeader, apiKey: '' })
  }, [])

  const load = useCallback(async (signal?: AbortSignal) => {
    setBusy('load')
    setMessage(null)
    try {
      const res = await fetch(endpoint, { cache: 'no-store', signal })
      const json = await res.json()
      if (!res.ok || !json.success) throw new Error()
      if (!signal?.aborted) accept(json.data)
    } catch {
      if (!signal?.aborted) setMessage({ ok: false, text: '无法读取工商接口配置，请检查本机授权后重试。' })
    } finally {
      if (!signal?.aborted) setBusy(null)
    }
  }, [accept])

  useEffect(() => {
    const controller = new AbortController()
    void load(controller.signal)
    return () => controller.abort()
  }, [load])

  function edit(patch: Partial<typeof form>) {
    const resetKey = !!form.apiKey && (patch.apiUrl != null || patch.apiHeader != null)
    setForm({ ...form, ...patch, ...(resetKey && { apiKey: '' }) })
    setMessage(resetKey ? { ok: false, text: '地址或请求头已变更，请重新输入专用密钥。' } : null)
  }

  async function save(clearKey = false) {
    if (!saved || busy) return
    if (clearKey && !window.confirm('清除本机已存的工商密钥并放弃此处未保存的输入？已有企业档案不会删除。')) return
    setBusy(clearKey ? 'clear' : 'save')
    setMessage(null)
    try {
      const fields = clearKey ? { apiUrl: saved.apiUrl, apiHeader: saved.apiHeader, apiKey: '' } : form
      const res = await fetch(endpoint, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ ...fields, clearKey }),
      })
      const json = await res.json()
      if (!res.ok || !json.success) {
        setMessage({ ok: false, text: res.status === 401 ? '本机授权已失效，请刷新后重新授权。' : json.message || '保存失败，请检查接口配置。' })
        return
      }
      if (clearKey && json.data?.apiKeyConfigured !== false) throw new Error()
      accept(json.data)
      setMessage({ ok: true, text: clearKey ? '已清除工商密钥。' : '配置已保存，未发起工商查询。' })
    } catch {
      setMessage({ ok: false, text: '未能确认保存结果，请刷新后核对工商配置。' })
    } finally {
      setBusy(null)
    }
  }

  return (
    <Card aria-busy={!!busy}>
      <CardHeader className="pb-4">
        <CardTitle className="flex items-center gap-2"><Building2 className="size-5 text-primary" aria-hidden />工商查询 API</CardTitle>
        <CardDescription>个人求职可以留空。Get Job 不提供工商密钥，也不会自动开通或购买第三方服务。</CardDescription>
      </CardHeader>
      <CardContent className="space-y-4 text-sm">
        <section aria-label="免密钥核查" className="rounded-2xl border border-primary/15 bg-primary/[.045] p-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h3 className="flex items-center gap-2 font-semibold"><ClipboardCheck className="size-4 text-primary" aria-hidden />不用 API，也能核查公司</h3>
            <a href="/candidates" target="_blank" rel="noopener noreferrer"
              className="inline-flex items-center gap-1 text-xs font-semibold text-primary hover:underline">
              去候选池<ArrowUpRight aria-hidden className="size-3.5" />
            </a>
          </div>
          <ol className="mt-2 list-decimal space-y-1 pl-4 text-[13px] leading-6 text-muted-foreground">
            <li>点岗位卡片的「企业风险」，用企业全称核对主体。也可以打开企查查或国家企业信用信息公示系统。</li>
            <li>在档案中手填，或选「粘贴企查查文本解析」。只粘贴有权使用的企业概况，核对后点「解析并归档到本公司」。</li>
          </ol>
          <p className="mt-2 text-xs leading-5 text-muted-foreground">手填和粘贴由本机处理，不调用 AI 或工商接口。外部网站可能要求登录或收费。</p>
        </section>
        <details className="rounded-xl border px-4 py-3 text-[13px] leading-6 [overflow-wrap:anywhere]">
          <summary className="cursor-pointer font-semibold text-primary">从哪里申请 API？先核对资格与兼容性</summary>
          <div className="mt-3 space-y-2.5 text-muted-foreground">
            <p><strong className="text-foreground">个人能申请吗？</strong>取决于具体接口。网站会员不等于接口权限。
              <a className="mx-1 inline-flex items-center gap-0.5 text-primary hover:underline" href="https://openapi.qcc.com/dataApi/410"
                target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer">企查查企业工商信息<ExternalLink className="size-3" aria-hidden /></a>
              限企业实名，要求动态签名，不能只填 Key 直连。</p>
            <p><strong className="text-foreground">从哪里拿凭据？</strong>先向服务商确认个人资格、价格和调用限额。以华为云商店为例，
              已获授权且商家开启简易认证时，按
              <a className="mx-1 inline-flex items-center gap-0.5 text-primary hover:underline"
                href="https://support.huaweicloud.com/ug-marketplace/zh-cn_topic_0203254658.html"
                target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer">官方 AppCode 指引<ExternalLink className="size-3" aria-hidden /></a>
              创建凭据，按商品文档填写地址和请求头（如 <code>X-Apig-AppCode</code>）。</p>
            <p><strong className="text-foreground">开通前核对：</strong>目前只支持 HTTPS GET、单个固定鉴权请求头、按公司名返回企业详情的 JSON。
              不支持动态签名、POST 或多请求头鉴权。不要填搜索列表接口：多条结果只读取第一条，可能对应同名公司。</p>
          </div>
        </details>
        {!saved && (busy ? <p role="status">正在读取本机配置…</p> :
          <Button type="button" variant="outline" onClick={() => void load()}>重新读取</Button>)}
        {saved && <>
          <div className="flex flex-wrap items-center justify-between gap-1 border-t pt-4">
            <h3 className="font-semibold">已有接口，填写服务商提供的信息</h3>
            <span className="text-xs text-muted-foreground">{saved.needsRepair ? '旧配置不可用，请重新填写' : saved.configured ? '已配置 · 按需查询' : '未配置 · 可跳过'}
              {' · '}{saved.apiKeyConfigured ? '密钥已保存，不回显' : '未保存密钥'}</span>
          </div>
          <fieldset disabled={!!busy} className="grid min-w-0 gap-4 md:grid-cols-2">
            <div className="space-y-2 md:col-span-2">
              <Label htmlFor="company-api-url">HTTPS 接口地址</Label>
              <Input id="company-api-url" value={form.apiUrl} autoComplete="off" spellCheck={false}
                onChange={e => edit({ apiUrl: e.target.value })} placeholder="填写服务商提供的 HTTPS 详情接口，不是网站首页" />
              <p className="text-xs leading-5 text-muted-foreground">只在路径或查询参数中使用 <code>{'{company}'}</code>，省略时会追加 keyword 参数。不要把密钥写入地址。</p>
            </div>
            <div className="space-y-2">
              <Label htmlFor="company-api-header">鉴权请求头</Label>
              <Input id="company-api-header" value={form.apiHeader} autoComplete="off" spellCheck={false}
                onChange={e => edit({ apiHeader: e.target.value })} placeholder="Authorization" />
              <p className="text-xs leading-5 text-muted-foreground">使用 Authorization 且只填密钥时，自动添加 APPCODE 前缀。</p>
            </div>
            <div className="space-y-2">
              <Label htmlFor="company-api-key">工商 API Key / AppCode</Label>
              <Input id="company-api-key" type="password" value={form.apiKey} autoComplete="new-password" spellCheck={false}
                onChange={e => edit({ apiKey: e.target.value })} placeholder={saved.apiKeyConfigured ? '留空保留原密钥' : '填写工商接口专用密钥'} />
              <p className="text-xs leading-5 text-muted-foreground">修改地址或请求头时，请重新填写专用密钥或先清除原密钥。</p>
            </div>
          </fieldset>
          <div className="flex flex-wrap gap-2">
            <Button type="button" disabled={!!busy} onClick={() => void save()}>
              {busy === 'save' ? <Loader2 className="animate-spin" /> : <Save />}保存工商接口配置
            </Button>
            {saved.apiKeyConfigured && <Button type="button" variant="outline" disabled={!!busy} onClick={() => void save(true)}>
              清除已存密钥
            </Button>}
          </div>
        </>}
        {message && <p role={message.ok ? 'status' : 'alert'} className={message.ok ? 'text-emerald-800 dark:text-emerald-300' : 'text-destructive'}>{message.text}</p>}
        <p className="border-t pt-4 leading-6 text-muted-foreground">在企业档案点击「拉取工商 API」才会向你配置的服务商发送公司名和工商凭据，可能产生费用。不会使用 AI 或 Jev 密钥。</p>
      </CardContent>
    </Card>
  )
}
